package riskengine;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.stream.Collectors;
import org.HdrHistogram.Histogram;

/**
 * The settings of one run, which {@link BenchmarkSuite} passes to the run's JVM as arguments.
 *
 * @param setup the setup's letter in the spec, such as C
 * @param run which repetition this is
 * @param rate messages per second
 * @param warmup messages to discard before measuring
 * @param messages messages to measure
 * @param results the file that the run adds its result to
 * @param pauseLog the log of the JVM's pauses
 * @param journalFile the journal to create
 * @param waitMode what the handler threads do while they wait
 * @param cpus where the threads of the pipeline run
 * @param journalDir the folder for the journal, or {@link #NO_JOURNAL}
 */
public record RunSettings(String setup, int run, long rate, long warmup, long messages,
    Path results,
    Path pauseLog, Path journalFile, WaitMode waitMode, CpuLayout cpus, String journalDir)
{

  /** Takes the place of the journal's folder when there is no journal. */
  public static final String NO_JOURNAL = "none";

  /** How many arguments the settings take. A program can have more of its own after them. */
  public static final int ARGUMENTS = 11;

  /** Seed of the order flow, the same for every run so that all runs do the same work. */
  public static final long SEED = 1;

  /**
   * Reads the settings from a program's arguments.
   *
   * @param args the settings, in the order of this record's fields
   * @return the settings
   */
  public static RunSettings parse(String[] args)
  {
    return new RunSettings(args[0], Integer.parseInt(args[1]), Long.parseLong(args[2]),
        Long.parseLong(args[3]), Long.parseLong(args[4]), Path.of(args[5]), Path.of(args[6]),
        Path.of(args[7]), WaitMode.parse(args[8]), CpuLayout.parse(args[9]), args[10]);
  }

  /**
   * Counts the messages in the run.
   *
   * @return the messages in the warm-up and the measured part
   */
  public long totalMessages()
  {
    return warmup + messages;
  }

  /**
   * Creates the journal.
   *
   * @return the journal, or null if the run has none
   * @throws IOException if the journal cannot be created
   */
  public Journal createJournal() throws IOException
  {
    return journalDir.equals(NO_JOURNAL) ? null : new Journal(journalFile, totalMessages());
  }

  /**
   * Creates a risk handler that suits the order flow.
   *
   * @return the handler, with no positions or open orders
   */
  public static RiskHandler createRiskHandler()
  {
    return new RiskHandler(OrderFlow.limits(), OrderFlow.SYMBOLS, OrderFlow.MAX_OPEN_ORDERS);
  }

  /**
   * Adds the run's result to the results file.
   *
   * @param recorder has the latencies and counts
   * @param cpuLabel the CPUs of every thread, or none
   * @param maxPause longest time that a JVM stopped every thread while measuring
   * @param collections garbage collections, by collector
   * @throws IOException if the result cannot be written
   */
  public void store(LatencyRecorder recorder, String cpuLabel, long maxPause, String collections)
      throws IOException
  {
    Histogram latency = recorder.histogram();
    BenchmarkResult result = new BenchmarkResult(setup, run, rate, waitMode.label(), cpuLabel,
        journalDir, warmup, messages, recorder.accepted(), recorder.rejected(),
        latency.getValueAtPercentile(50), latency.getValueAtPercentile(99),
        latency.getValueAtPercentile(99.9), latency.getMaxValue(), maxPause, collections,
        System.getProperty("bench.cpu", "unknown"),
        System.getProperty("os.name") + " " + System.getProperty("os.version"),
        System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version"),
        flags());
    Files.writeString(results, result.toCsv() + "\n", StandardOpenOption.APPEND);
  }

  /**
   * Counts the garbage collections so far. ZGC reports its cycles and its short pauses separately.
   *
   * @return each collector's name and count
   */
  public static String collections()
  {
    return ManagementFactory.getGarbageCollectorMXBeans().stream()
        .map((GarbageCollectorMXBean gc) -> gc.getName() + "=" + gc.getCollectionCount())
        .collect(Collectors.joining("; "));
  }

  /**
   * Lists the JVM flags, without the system properties that the suite adds.
   *
   * @return the flags, separated by spaces
   */
  private static String flags()
  {
    return ManagementFactory.getRuntimeMXBean().getInputArguments().stream()
        .filter(argument -> !argument.startsWith("-D")).collect(Collectors.joining(" "));
  }
}
