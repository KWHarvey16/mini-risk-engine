package riskengine;

import java.util.List;
import java.util.stream.Stream;

/**
 * Which logical CPUs the two busy threads of the generator's process are pinned to, or
 * {@link #UNPINNED}. The engine's threads use a {@link CpuLayout}.
 *
 * @param generator CPU of the thread that sends the orders
 * @param receiver CPU of the thread that receives the replies
 */
public record ClientCpus(int generator, int receiver)
{

  /** Neither thread is pinned. */
  public static final ClientCpus UNPINNED = new ClientCpus(CpuLayout.UNPINNED.generator(),
      CpuLayout.UNPINNED.generator());

  /** The label of {@link #UNPINNED}. */
  private static final String UNPINNED_LABEL = "none";

  /**
   * Reads CPUs written by {@link #label}.
   *
   * @param label "none", or the CPU numbers of the generator and the receiver, such as "0+1"
   * @return the CPUs
   * @throws IllegalArgumentException if the label is neither, or uses a CPU twice
   */
  public static ClientCpus parse(String label)
  {
    if (label.equals(UNPINNED_LABEL)) {
      return UNPINNED;
    }
    if (!label.matches("\\d{1,4}\\+\\d{1,4}")) {
      throw new IllegalArgumentException(
          "client CPUs must be \"none\" or two numbers such as 0+1, but were " + label);
    }
    List<Integer> cpus = Stream.of(label.split("\\+")).map(Integer::valueOf).toList();
    if (cpus.get(0).equals(cpus.get(1))) {
      throw new IllegalArgumentException("each thread needs its own CPU, but they were " + label);
    }
    return new ClientCpus(cpus.get(0), cpus.get(1));
  }

  /**
   * Returns the text used in settings and results.
   *
   * @return "none", or the two CPU numbers separated by a plus sign
   */
  public String label()
  {
    return equals(UNPINNED) ? UNPINNED_LABEL : generator + "+" + receiver;
  }

  /**
   * Checks that no CPU is also used by the engine. Two busy-spinning threads on one CPU would spoil
   * the result.
   *
   * @param engine where the engine's threads run
   * @throws IllegalArgumentException if a CPU is used twice
   */
  public void requireSeparateFrom(CpuLayout engine)
  {
    if (equals(UNPINNED) || engine.equals(CpuLayout.UNPINNED)) {
      return;
    }
    List<Integer> used = List.of(engine.generator(), engine.journal(), engine.risk(),
        engine.recorder());
    if (used.contains(generator) || used.contains(receiver)) {
      throw new IllegalArgumentException("each thread needs its own CPU, but the client has "
          + label() + " and the engine has " + engine.label());
    }
  }
}
