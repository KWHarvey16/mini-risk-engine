package riskengine;

import com.lmax.disruptor.BusySpinWaitStrategy;
import com.lmax.disruptor.ExceptionHandler;
import com.lmax.disruptor.RingBuffer;
import com.lmax.disruptor.dsl.Disruptor;
import com.lmax.disruptor.dsl.ProducerType;
import com.lmax.disruptor.util.DaemonThreadFactory;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The ring buffer and its handlers: the journal, the risk handler, then the latency recorder. Each
 * handler has its own thread, which busy-spins while it waits. The risk handler sees each message
 * after the journal has handled it. If the journal cannot store one, for example because it is
 * full, the message still continues, but {@link #awaitLast} reports that the run failed. Only one
 * thread may call {@link #send}. The events are created with the ring buffer and reused, so sending
 * a message allocates nothing.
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
   * Creates the pipeline and starts its handler threads.
   *
   * @param flow decides what each message contains
   * @param journal stores each message first; the caller closes it after closing the pipeline
   * @param riskHandler checks each message; from now on only its handler thread may use it
   * @param recorder records each result
   */
  public Pipeline(OrderFlow flow, Journal journal, RiskHandler riskHandler,
      LatencyRecorder recorder)
  {
    this.flow = flow;
    this.recorder = recorder;
    disruptor = new Disruptor<>(OrderEvent::new, RING_SIZE, DaemonThreadFactory.INSTANCE,
        ProducerType.SINGLE, new BusySpinWaitStrategy());
    disruptor.setDefaultExceptionHandler(new FailureKeeper());
    disruptor.handleEventsWith(journal)
        .then((event, sequence, endOfBatch) -> riskHandler.onEvent(event))
        .then(recorder);
    ringBuffer = disruptor.start();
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
