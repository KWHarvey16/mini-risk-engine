package riskengine;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Which logical CPU each thread is pinned to, or {@link #UNPINNED} to let the operating system
 * choose. Two logical CPUs can share one physical core; which ones do depends on the machine.
 *
 * <p>This version has no journal. The journal's CPU is still part of the layout, so that the same
 * setting puts the other threads on the same CPUs as in the versions that have one.
 *
 * @param generator CPU of the thread that sends the messages
 * @param journal not used here; the CPU of the journal's thread in later versions
 * @param risk CPU of the risk handler's thread
 * @param recorder CPU of the latency recorder's thread
 */
public record CpuLayout(int generator, int journal, int risk, int recorder)
{

  /** Stands for no CPU in {@link #UNPINNED}. */
  private static final int ANY = -1;

  /** No thread is pinned. */
  public static final CpuLayout UNPINNED = new CpuLayout(ANY, ANY, ANY, ANY);

  /** The label of {@link #UNPINNED}. */
  private static final String UNPINNED_LABEL = "none";

  /**
   * Reads a layout written by {@link #label}.
   *
   * @param label "none", or the CPU numbers of the generator, journal, risk handler and recorder,
   *        such as "0+2+4+6"
   * @return the layout
   * @throws IllegalArgumentException if the label is neither, or uses a CPU twice
   */
  public static CpuLayout parse(String label)
  {
    if (label.equals(UNPINNED_LABEL)) {
      return UNPINNED;
    }
    if (!label.matches("\\d{1,4}(\\+\\d{1,4}){3}")) {
      throw new IllegalArgumentException(
          "CPUs must be \"none\" or four numbers such as 0+2+4+6, but were " + label);
    }
    List<Integer> cpus = Stream.of(label.split("\\+")).map(Integer::valueOf).toList();
    Set<Integer> different = new HashSet<>(cpus);
    if (different.size() < cpus.size()) {
      throw new IllegalArgumentException("each thread needs its own CPU, but they were " + label);
    }
    return new CpuLayout(cpus.get(0), cpus.get(1), cpus.get(2), cpus.get(3));
  }

  /**
   * Returns the text used in settings and results.
   *
   * @return "none", or the four CPU numbers separated by plus signs
   */
  public String label()
  {
    if (equals(UNPINNED)) {
      return UNPINNED_LABEL;
    }
    return generator + "+" + journal + "+" + risk + "+" + recorder;
  }

  /**
   * Pins the calling thread, or does nothing if the CPU comes from {@link #UNPINNED}.
   *
   * @param cpu one of this layout's CPUs
   * @throws IllegalStateException if the thread cannot be pinned to that CPU
   */
  static void pinCurrentThread(int cpu)
  {
    if (cpu != ANY) {
      CpuPinning.pinCurrentThread(cpu);
    }
  }
}
