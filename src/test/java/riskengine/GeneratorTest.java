package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests the pacing loop with a simulated clock, which moves on a little each time it is read. A
 * loop that never reads the clock again while it waits will hang until the timeout.
 */
@Timeout(value = 5, threadMode = SEPARATE_THREAD)
class GeneratorTest
{

  /** One million messages per second, so one every {@link #INTERVAL} nanoseconds. */
  private static final long RATE = 1_000_000;
  /** Nanoseconds between messages at {@link #RATE}. */
  private static final long INTERVAL = 1_000;

  /** The simulated time. Starts below zero, as {@link System#nanoTime()} may. */
  private long now = -50_000;
  /** How far the simulated clock moves each time it is read. */
  private long clockStep = 1;
  /** The message that is slow to send, or -1 for none. */
  private long slowMessage = -1;
  /** How long the slow message takes to send. */
  private long slowTime;
  /** Sequence of each message sent. */
  private final List<Long> sequences = new ArrayList<>();
  /** Intended time of each message sent. */
  private final List<Long> intendedTimes = new ArrayList<>();
  /** Simulated time at which each message was sent. */
  private final List<Long> sentTimes = new ArrayList<>();

  /** Messages are numbered from zero, with none missing or repeated. */
  @Test
  void sendsEverySequenceOnceAndInOrder()
  {
    run(RATE, 100);

    assertEquals(100, sequences.size());
    for (int i = 0; i < 100; i++) {
      assertEquals(i, sequences.get(i));
    }
  }

  /** Asking for no messages sends none. */
  @Test
  void countOfZeroSendsNothing()
  {
    run(RATE, 0);

    assertEquals(0, sequences.size());
  }

  /** Intended times are exactly one interval apart, however long each send takes. */
  @Test
  void intendedTimesAreEvenlySpaced()
  {
    run(RATE, 100);

    assertOnSchedule();
  }

  /** The schedule starts when the generator does, not in the past. */
  @Test
  void firstMessageIsNotDueBeforeTheStart()
  {
    long start = now;

    run(RATE, 1);

    assertTrue(intendedTimes.getFirst() >= start);
  }

  /** When the interval is not a whole number of nanoseconds, rounding errors do not add up. */
  @Test
  void scheduleDoesNotDriftWhenTheIntervalIsNotWhole()
  {
    clockStep = 100;
    int rate = 300_000;

    run(rate, rate + 1);

    long first = intendedTimes.getFirst();
    assertEquals(1_000_000_000, intendedTimes.get(rate) - first, "offset after one second");
    for (int i = 0; i <= rate; i++) {
      double exact = i * 1e9 / rate;
      assertEquals(exact, intendedTimes.get(i) - first, 1.0, "offset of message " + i);
    }
  }

  /** No message is sent before it is due. */
  @Test
  void neverSendsEarly()
  {
    run(RATE, 100);

    for (int i = 0; i < 100; i++) {
      assertTrue(sentTimes.get(i) >= intendedTimes.get(i), "message " + i + " was early");
    }
  }

  /** While the generator keeps up, each message is sent as soon as it is due. */
  @Test
  void sendsPromptlyWhenOnSchedule()
  {
    run(RATE, 100);

    for (int i = 0; i < 100; i++) {
      long late = sentTimes.get(i) - intendedTimes.get(i);
      assertTrue(late < INTERVAL / 10, "message " + i + " was " + late + " ns late");
    }
  }

  /** A slow send makes later messages late, but does not change when they were due. */
  @Test
  void stallDoesNotMoveTheSchedule()
  {
    slowMessage = 10;
    slowTime = 50 * INTERVAL;

    run(RATE, 100);

    assertOnSchedule();
  }

  /** After a slow send, overdue messages go out at once, until the generator is back on time. */
  @Test
  void catchesUpAfterAStall()
  {
    slowMessage = 10;
    slowTime = 50 * INTERVAL;

    run(RATE, 100);

    long stallEnd = sentTimes.get(10) + slowTime;
    for (int i = 11; i < 60; i++) {
      long waited = sentTimes.get(i) - stallEnd;
      assertTrue(waited < INTERVAL, "message " + i + " waited " + waited + " ns after the stall");
    }
    long late = sentTimes.get(99) - intendedTimes.get(99);
    assertTrue(late < INTERVAL / 10, "still " + late + " ns late at the end");
  }

  /** The rate must be at least one message per second. */
  @Test
  void refusesARateBelowOne()
  {
    assertThrows(IllegalArgumentException.class,
        () -> new Generator(0, this::readClock, this::send));
  }

  /** The number of messages cannot be negative. */
  @Test
  void refusesANegativeCount()
  {
    assertThrows(IllegalArgumentException.class, () -> run(RATE, -1));
    assertEquals(0, sequences.size());
  }

  /** A count so large that the schedule could overflow is refused before anything is sent. */
  @Test
  void refusesACountAboveTheMaximum()
  {
    assertThrows(IllegalArgumentException.class, () -> run(RATE, Generator.MAX_COUNT + 1));
    assertThrows(IllegalArgumentException.class, () -> run(RATE, Long.MAX_VALUE));
    assertEquals(0, sequences.size());
  }

  /** Checks that every intended time is a whole number of intervals after the first. */
  private void assertOnSchedule()
  {
    long first = intendedTimes.getFirst();
    for (int i = 0; i < intendedTimes.size(); i++) {
      assertEquals(i * INTERVAL, intendedTimes.get(i) - first, "offset of message " + i);
    }
  }

  /** Runs a generator on the simulated clock. */
  private void run(long rate, long count)
  {
    new Generator(rate, this::readClock, this::send).run(count);
  }

  /** Returns the simulated time, after moving it on by one step. */
  private long readClock()
  {
    now += clockStep;
    return now;
  }

  /** Notes what was sent and when, and takes a long time over the slow message. */
  private void send(long sequence, long intendedTime)
  {
    sequences.add(sequence);
    intendedTimes.add(intendedTime);
    sentTimes.add(now);
    if (sequence == slowMessage) {
      now += slowTime;
    }
  }
}
