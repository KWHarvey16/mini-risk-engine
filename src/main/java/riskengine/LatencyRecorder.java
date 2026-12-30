package riskengine;

import com.lmax.disruptor.EventHandler;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.HdrHistogram.Histogram;

/**
 * The last handler: records how long after its intended time each message was finished. Only the
 * handler's own thread may touch the results until {@link #awaitLast} has returned true.
 */
public final class LatencyRecorder implements EventHandler<EventSlot>
{

  /** The longest latency that can be recorded: one hour. */
  private static final long MAX_LATENCY_NANOS = TimeUnit.HOURS.toNanos(1);

  /** Latencies in nanoseconds, accurate to three significant digits. */
  private final Histogram histogram = new Histogram(MAX_LATENCY_NANOS, 3);

  /** Opened when the last message has been recorded. */
  private final CountDownLatch done = new CountDownLatch(1);

  /** The current time in nanoseconds, on the same clock as the generator. */
  private final LongSupplier clock;

  /** How many messages at the start are not part of the result. */
  private final long warmupMessages;

  /** Sequence of the last message. */
  private final long lastSequence;

  /** When the first message after the warm-up was due. */
  private long measuredFrom;

  /** Messages accepted since the warm-up. */
  private long accepted;

  /** Messages rejected since the warm-up. */
  private long rejected;

  /**
   * Creates a recorder for one run.
   *
   * @param clock the current time in nanoseconds, on the same clock as the generator
   * @param warmupMessages how many messages to discard at the start
   * @param measuredMessages how many messages to measure after that
   */
  public LatencyRecorder(LongSupplier clock, long warmupMessages, long measuredMessages)
  {
    this.clock = clock;
    this.warmupMessages = warmupMessages;
    lastSequence = warmupMessages + measuredMessages - 1;
  }

  @Override
  public void onEvent(EventSlot slot, long ringSequence, boolean endOfBatch)
  {
    OrderEvent event = slot.event;
    if (event.sequence == warmupMessages) {
      // Everything so far was recorded only to warm up this code.
      histogram.reset();
      measuredFrom = event.intendedTime;
      accepted = 0;
      rejected = 0;
    }

    histogram.recordValue(clock.getAsLong() - event.intendedTime);
    if (event.result == OrderEvent.RESULT_ACCEPT) {
      accepted++;
    }
    else {
      rejected++;
    }

    if (event.sequence == lastSequence) {
      done.countDown();
    }
  }

  /**
   * Waits for the last message to be recorded.
   *
   * @param timeoutMillis how long to wait
   * @return whether the last message has been recorded
   * @throws InterruptedException if the thread is interrupted while waiting
   */
  public boolean awaitLast(long timeoutMillis) throws InterruptedException
  {
    return done.await(timeoutMillis, TimeUnit.MILLISECONDS);
  }

  /**
   * Returns the latencies measured after the warm-up.
   *
   * @return the histogram, in nanoseconds
   */
  public Histogram histogram()
  {
    return histogram;
  }

  /**
   * Returns when the measured part of the run started.
   *
   * @return when the first message after the warm-up was due, on the generator's clock
   */
  public long measuredFrom()
  {
    return measuredFrom;
  }

  /**
   * Returns how many messages were accepted after the warm-up.
   *
   * @return the number of accepted messages
   */
  public long accepted()
  {
    return accepted;
  }

  /**
   * Returns how many messages were rejected after the warm-up.
   *
   * @return the number of rejected messages
   */
  public long rejected()
  {
    return rejected;
  }
}
