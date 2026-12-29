package riskengine;

import java.util.function.LongSupplier;

/**
 * Sends messages at a fixed rate. Each message has an intended time, set by the schedule alone:
 * message {@code n} is due {@code n / rate} seconds after the first. When the generator falls
 * behind, the schedule does not move, so the late messages count as late.
 */
public final class Generator
{

  /** Receives each message as it is sent. */
  @FunctionalInterface
  public interface Sink
  {

    /**
     * Sends one message.
     *
     * @param sequence position in the stream, starting at 0
     * @param intendedTime when the message was due, on the generator's clock
     */
    void send(long sequence, long intendedTime);
  }

  /**
   * Most messages in one run. A message number up to this, multiplied by the nanoseconds in a
   * second, still fits in a {@code long}.
   */
  public static final long MAX_COUNT = Long.MAX_VALUE / 1_000_000_000;

  /** Messages per second. */
  private final long ratePerSecond;

  /** The current time in nanoseconds. Like {@link System#nanoTime()}, it can be negative. */
  private final LongSupplier clock;

  /** Where the messages go. */
  private final Sink sink;

  /**
   * Creates a generator. Nothing is sent until {@link #run} is called.
   *
   * @param ratePerSecond messages per second, at least 1
   * @param clock the current time in nanoseconds
   * @param sink where the messages go
   * @throws IllegalArgumentException if the rate is less than 1
   */
  public Generator(long ratePerSecond, LongSupplier clock, Sink sink)
  {
    if (ratePerSecond < 1) {
      throw new IllegalArgumentException("rate must be at least 1, but was " + ratePerSecond);
    }
    this.ratePerSecond = ratePerSecond;
    this.clock = clock;
    this.sink = sink;
  }

  /**
   * Sends the messages on schedule, and returns once the last one is sent. A message is never sent
   * before its intended time. One that is already late is sent at once.
   *
   * @param count how many messages to send, from 0 to {@link #MAX_COUNT}
   * @throws IllegalArgumentException if count is out of range
   */
  public void run(long count)
  {
    if (count < 0 || count > MAX_COUNT) {
      throw new IllegalArgumentException(
          "count must be from 0 to " + MAX_COUNT + ", but was " + count);
    }

    long sequence = 0;
    long startTime = clock.getAsLong();
    long nextIntendedTime = startTime;
    while (sequence < count) {
      long curTime = clock.getAsLong(); // can be negative
      if (curTime - nextIntendedTime >= 0) {
        sink.send(sequence, nextIntendedTime);
        sequence++;
        nextIntendedTime = startTime + sequence * 1_000_000_000 / ratePerSecond;
      }
    }
  }
}
