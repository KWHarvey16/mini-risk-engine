package riskengine;

import com.lmax.disruptor.BusySpinWaitStrategy;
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
 * The ring buffer and its handlers: the risk handler, then the latency recorder. Each handler has
 * its own thread, which busy-spins while it waits and can be pinned to a CPU. Only one thread may
 * call {@link #send}. The events are created with the ring buffer and reused, so sending a message
 * allocates nothing.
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
  private final OrderFlow flow;

  /** The last handler. */
  private final LatencyRecorder recorder;

  /** The first exception thrown by a handler, or null. */
  private final AtomicReference<Throwable> failure = new AtomicReference<>();

  /**
   * Creates the pipeline and starts its handler threads, which are not pinned.
   *
   * @param flow decides what each message contains
   * @param riskHandler checks each message; from now on only its handler thread may use it
   * @param recorder records each result
   */
  public Pipeline(OrderFlow flow, RiskHandler riskHandler, LatencyRecorder recorder)
  {
    this(flow, riskHandler, recorder, CpuLayout.UNPINNED);
  }

  /**
   * Creates the pipeline and starts its handler threads. Returns once they are pinned. The caller
   * pins the thread that sends the messages.
   *
   * @param flow decides what each message contains
   * @param riskHandler checks each message; from now on only its handler thread may use it
   * @param recorder records each result
   * @param cpus where the handler threads run
   * @throws IllegalStateException if a thread cannot be pinned
   */
  public Pipeline(OrderFlow flow, RiskHandler riskHandler, LatencyRecorder recorder,
      CpuLayout cpus)
  {
    this.flow = flow;
    this.recorder = recorder;
    // The Disruptor asks for the threads in the order that the handlers are added below.
    Iterator<HandlerThread> threads = List.of(new HandlerThread("risk", cpus.risk()),
        new HandlerThread("recorder", cpus.recorder())).iterator();
    List<CompletableFuture<Void>> pinned = new ArrayList<>();
    disruptor = new Disruptor<>(OrderEvent::new, RING_SIZE,
        task -> threads.next().create(task, pinned), ProducerType.SINGLE,
        new BusySpinWaitStrategy());
    disruptor.setDefaultExceptionHandler(new FailureKeeper());
    disruptor.handleEventsWith((event, sequence, endOfBatch) -> riskHandler.onEvent(event))
        .then(recorder);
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
    flow.next(event);
    ringBuffer.publish(slot);
  }

  /**
   * Waits until the recorder has seen the last message.
   *
   * @throws InterruptedException if the thread is interrupted while waiting
   * @throws IllegalStateException if a handler threw an exception
   */
  public void awaitLast() throws InterruptedException
  {
    boolean done = false;
    while (!done) {
      done = recorder.awaitLast(100);
      if (failure.get() != null) {
        throw new IllegalStateException("a handler failed", failure.get());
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
      failure.compareAndSet(null, exception);
    }

    @Override
    public void handleOnStartException(Throwable exception)
    {
      failure.compareAndSet(null, exception);
    }

    @Override
    public void handleOnShutdownException(Throwable exception)
    {
      failure.compareAndSet(null, exception);
    }
  }
}
