package riskengine;

import com.lmax.disruptor.EventHandler;
import com.lmax.disruptor.ExceptionHandler;
import com.lmax.disruptor.RingBuffer;
import com.lmax.disruptor.dsl.Disruptor;
import com.lmax.disruptor.dsl.ProducerType;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The ring buffer and its handlers: the journal, the risk handler, then a last handler, which
 * records the latency or sends the result to another process. Each handler has its own thread,
 * which can be pinned to a CPU. A {@link WaitMode} decides what the threads do while they wait. The
 * risk handler sees each message after the journal has handled it. If the journal cannot store one,
 * for example because it is full, the message still continues, but {@link #awaitLast} reports that
 * the run failed. Only one thread may call {@link #send}. The events are created with the ring
 * buffer and reused, so sending a message allocates nothing. The journal can be left out, to
 * measure what it costs.
 */
public final class Pipeline implements AutoCloseable
{

  /** Slots in the ring buffer, a power of two. */
  private static final int RING_SIZE = 16_384;

  /** Runs the handlers. */
  private final Disruptor<OrderEvent> disruptor;

  /** Where messages are published. */
  private final RingBuffer<OrderEvent> ringBuffer;

  /** Decides what each message contains. */
  private final EventSource source;

  /** The last handler. */
  private final LastHandler last;

  /** Names the handler that failed first, with its exception as the cause, or is null. */
  private final AtomicReference<IllegalStateException> failure = new AtomicReference<>();

  /**
   * Creates the pipeline and starts its handler threads, which busy-spin and are not pinned.
   *
   * @param source decides what each message contains
   * @param journal stores each message first; the caller closes it after closing the pipeline
   * @param riskHandler checks each message; from now on only its handler thread may use it
   * @param last handles each message last
   */
  public Pipeline(EventSource source, Journal journal, RiskHandler riskHandler,
      LastHandler last)
  {
    this(source, journal, riskHandler, last, WaitMode.BUSY_SPIN, CpuLayout.UNPINNED);
  }

  /**
   * Creates the pipeline and starts its handler threads. Returns once they are pinned. The caller
   * pins the thread that sends the messages.
   *
   * @param source decides what each message contains
   * @param journal stores each message first; the caller closes it after closing the pipeline.
   *        May be null, to leave out the journal and its thread
   * @param riskHandler checks each message; from now on only its handler thread may use it
   * @param last handles each message last
   * @param waitMode what the handler threads do while they wait
   * @param cpus where the handler threads run
   * @throws IllegalStateException if a thread cannot be pinned
   */
  public Pipeline(EventSource source, Journal journal, RiskHandler riskHandler,
      LastHandler last, WaitMode waitMode, CpuLayout cpus)
  {
    this.source = source;
    this.last = last;
    // The Disruptor asks for the threads in the order that the handlers are added below.
    List<HandlerThread> handlerThreads = new ArrayList<>();
    if (journal != null) {
      handlerThreads.add(new HandlerThread("journal", cpus.journal()));
    }
    handlerThreads.add(new HandlerThread("risk", cpus.risk()));
    handlerThreads.add(new HandlerThread("recorder", cpus.recorder()));
    Iterator<HandlerThread> threads = handlerThreads.iterator();
    List<CompletableFuture<Void>> pinned = new ArrayList<>();
    disruptor = new Disruptor<>(OrderEvent::new, RING_SIZE,
        task -> threads.next().create(task, pinned), ProducerType.SINGLE, waitMode.newStrategy());
    disruptor.setDefaultExceptionHandler(new FailureKeeper());
    EventHandler<OrderEvent> risk = (event, sequence, endOfBatch) -> riskHandler.onEvent(event);
    if (journal != null) {
      disruptor.handleEventsWith(journal).then(risk).then(last);
    }
    else {
      disruptor.handleEventsWith(risk).then(last);
    }
    ringBuffer = disruptor.start();
    try {
      pinned.forEach(CompletableFuture::join);
    }
    catch (CompletionException exception) {
      disruptor.halt();
      throw new IllegalStateException("cannot pin the handler threads", exception.getCause());
    }
  }

  /**
   * Publishes the next message. Waits if the ring buffer is full, which makes later messages late.
   *
   * @param sequence position in the stream, starting at 0
   * @param intendedTime when the message was due, in nanoseconds
   */
  public void send(long sequence, long intendedTime)
  {
    long slot = ringBuffer.next();
    OrderEvent event = ringBuffer.get(slot);
    event.sequence = sequence;
    event.intendedTime = intendedTime;
    event.result = OrderEvent.RESULT_NONE; // Clears the result of the slot's last message.
    source.next(event);
    ringBuffer.publish(slot);
  }

  /**
   * Waits until the last handler has seen the last message.
   *
   * @throws InterruptedException if the thread is interrupted while waiting
   * @throws IllegalStateException if a handler threw an exception
   */
  public void awaitLast() throws InterruptedException
  {
    boolean done = false;
    while (!done) {
      done = last.awaitLast(100);
      if (failure.get() != null) {
        throw failure.get();
      }
    }
  }

  /** Stops the handler threads without waiting for messages still in the ring buffer. */
  @Override
  public void close()
  {
    disruptor.halt();
  }

  /**
   * Describes a handler's thread.
   *
   * @param name the handler's name
   * @param cpu where the thread runs, from a {@link CpuLayout}
   */
  private record HandlerThread(String name, int cpu)
  {

    /**
     * Creates the thread, which pins itself before it handles anything.
     *
     * @param task handles the messages
     * @param pinned gets a future that completes when the thread is pinned, or has failed to be
     * @return the thread, not started
     */
    Thread create(Runnable task, List<CompletableFuture<Void>> pinned)
    {
      CompletableFuture<Void> done = new CompletableFuture<>();
      pinned.add(done);
      Thread thread = new Thread(() -> {
        try {
          CpuLayout.pinCurrentThread(cpu);
          done.complete(null);
        }
        catch (Throwable exception) {
          done.completeExceptionally(exception);
        }
        // Runs even after a failure, because the Disruptor can only stop a handler that started.
        task.run();
      }, name);
      thread.setDaemon(true);
      return thread;
    }
  }

  /** Keeps the first exception from a handler, so that a run with a failure gives no result. */
  private final class FailureKeeper implements ExceptionHandler<OrderEvent>
  {

    @Override
    public void handleEventException(Throwable exception, long sequence, OrderEvent event)
    {
      keep(exception);
    }

    @Override
    public void handleOnStartException(Throwable exception)
    {
      keep(exception);
    }

    @Override
    public void handleOnShutdownException(Throwable exception)
    {
      keep(exception);
    }

    /**
     * Keeps an exception if it is the first. Runs on the thread of the handler that failed.
     *
     * @param exception the exception
     */
    private void keep(Throwable exception)
    {
      failure.compareAndSet(null, new IllegalStateException(
          "the " + Thread.currentThread().getName() + " handler failed", exception));
    }
  }
}
