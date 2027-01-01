package riskengine;

import com.lmax.disruptor.EventHandler;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.HdrHistogram.Histogram;

/**
 * The last handler: records how long after its intended time each message was finished. Only the
 * handler's own thread may touch the results until {@link #awaitLast} has returned true.
 *
 * <p>Nothing special may happen when the warm-up ends, because any delay there would count as
 * latency for the first measured messages. So the warm-up has its own set of results, and each
 * message picks its set by arithmetic. Clearing the results instead takes about half a millisecond.
 * An {@code if} that is first true at that point also costs time, because Java leaves such a branch
 * out of the compiled code and has to compile the method again.
 */
public final class LatencyRecorder implements EventHandler<EventSlot>
{

  /** The longest latency that can be recorded: one hour. */
  private static final long MAX_LATENCY_NANOS = TimeUnit.HOURS.toNanos(1);

  /** Index of the measured results in the arrays below. The warm-up's results are at index 0. */
  private static final int MEASURED = 1;

  /** How many rising and how many falling values are recorded before the run. */
  private static final int TRAINING_VALUES = 50_000;

  /** Latencies in nanoseconds, accurate to three significant digits. */
  private final Histogram[] histograms = { new Histogram(MAX_LATENCY_NANOS, 3),
      new Histogram(MAX_LATENCY_NANOS, 3) };

  /** Opened when the last message has been recorded. */
  private final CountDownLatch done = new CountDownLatch(1);

  /** The current time in nanoseconds, on the same clock as the generator. */
  private final LongSupplier clock;

  /** How many messages at the start are not part of the result. */
  private final long warmupMessages;

  /** Sequence of the last message. */
  private final long lastSequence;

  /** When the first message was due. */
  private final long[] firstDue = { Long.MAX_VALUE, Long.MAX_VALUE };

  /** Messages accepted. */
  private final long[] accepted = new long[2];

  /** Messages rejected. */
  private final long[] rejected = new long[2];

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
    if (warmupMessages > 0) {
      trainHistogram();
    }
  }

  /**
   * Shows Java that new highest and lowest values are normal, by recording some in the warm-up's
   * histogram. The first message of a run is very late, so the warm-up may never set a new highest
   * value after it. Java would then leave that branch out of the compiled code. The first measured
   * message always needs it, and would delay the next ones while Java goes back to slower code.
   */
  private void trainHistogram()
  {
    long middle = TimeUnit.MILLISECONDS.toNanos(1);
    for (int i = 0; i < TRAINING_VALUES; i++) {
      histograms[0].recordValue(middle + i);
      histograms[0].recordValue(middle - i);
    }
  }

  @Override
  public void onEvent(EventSlot slot, long ringSequence, boolean endOfBatch)
  {
    OrderEvent event = slot.event;
    // The sign bit of the difference: 0 during the warm-up and 1 after it.
    int part = (int) ((warmupMessages - 1 - event.sequence) >>> 63);

    histograms[part].recordValue(clock.getAsLong() - event.intendedTime);
    firstDue[part] = Math.min(firstDue[part], event.intendedTime);
    if (event.result == OrderEvent.RESULT_ACCEPT) {
      accepted[part]++;
    }
    else {
      rejected[part]++;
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
    return histograms[MEASURED];
  }

  /**
   * Returns when the measured part of the run started.
   *
   * @return when the first message after the warm-up was due, on the generator's clock
   */
  public long measuredFrom()
  {
    return firstDue[MEASURED];
  }

  /**
   * Returns how many messages were accepted after the warm-up.
   *
   * @return the number of accepted messages
   */
  public long accepted()
  {
    return accepted[MEASURED];
  }

  /**
   * Returns how many messages were rejected after the warm-up.
   *
   * @return the number of rejected messages
   */
  public long rejected()
  {
    return rejected[MEASURED];
  }
}
