package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.sun.management.ThreadMXBean;
import java.lang.management.ManagementFactory;

/**
 * Checks that code allocates nothing, by asking the JVM how many bytes the calling thread has
 * allocated. The JVM itself allocates a little the first time that code runs, so a check runs the
 * code for several rounds and needs one round with no allocation at all. Code that allocates for
 * every message allocates in every round, and always fails.
 */
public final class Allocations
{

  /** Enough messages to fill the order table and reuse every slot of the ring buffer. */
  public static final int MESSAGES = 200_000;

  /** Most rounds before a check fails. The JVM's own allocation is over after one or two. */
  static final int ROUNDS = 5;

  /** Counts the bytes that each thread allocates. */
  private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();

  /** Not used: this class has only static methods. */
  private Allocations()
  {
  }

  /**
   * Runs the code until a round allocates nothing on this thread, and fails if none does.
   *
   * @param code handles {@link #MESSAGES} messages
   */
  public static void assertAllocatesNothing(Runnable code)
  {
    long least = Long.MAX_VALUE;
    for (int round = 0; round < ROUNDS && least > 0; round++) {
      long before = THREADS.getCurrentThreadAllocatedBytes();
      code.run();
      least = Math.min(least, THREADS.getCurrentThreadAllocatedBytes() - before);
    }

    assertEquals(0, least, "bytes allocated for " + MESSAGES + " messages, in the best round");
  }
}
