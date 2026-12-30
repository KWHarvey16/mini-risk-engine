package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests how the JVM's pause log is read. */
class PauseLogTest
{

  /** Four pauses among other lines, in the format that JDK 25 writes. */
  private static final List<String> LINES = List.of("[100ns] Using G1", pause(1_000, 900),
      "[2990ns] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 35M->3M(64M) 5.083ms",
      pause(3_000, 200), pause(5_000, 300), pause(9_000, 800));

  /** Pauses that end before the period or start after it do not count. */
  @Test
  void findsTheLongestPauseInThePeriod()
  {
    assertEquals(300, PauseLog.longestPause(LINES, 2_000, 8_000));
  }

  /** A pause that is only partly inside the period counts in full. */
  @Test
  void countsAPauseThatOverlapsThePeriod()
  {
    assertEquals(900, PauseLog.longestPause(LINES, 500, 2_000));
    assertEquals(800, PauseLog.longestPause(LINES, 6_000, 8_500));
  }

  /** The result is zero when nothing paused. */
  @Test
  void isZeroWithoutPauses()
  {
    assertEquals(0, PauseLog.longestPause(LINES, 3_500, 4_000));
    assertEquals(0, PauseLog.longestPause(List.of(), 0, 1_000));
  }

  /** Creates the log line of a pause. */
  private static String pause(long end, long length)
  {
    return "[" + end + "ns] Safepoint \"G1CollectForAllocation\", Time since last: 789352300 ns,"
        + " Reaching safepoint: 4900 ns, At safepoint: 5192800 ns, Leaving safepoint: 5900 ns,"
        + " Total: " + length + " ns, Threads: 0 runnable, 13 total";
  }
}
