package riskengine;

import java.io.IOException;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.stream.Collectors;
import org.HdrHistogram.Histogram;

/** Measures one run in this JVM. {@link BenchmarkSuite} starts a new JVM for each run. */
public final class BenchmarkRun
{

  /** Seed of the order flow, the same for every run so that all runs do the same work. */
  private static final long SEED = 1;

  /** Not used: this class has only static methods. */
  private BenchmarkRun()
  {
  }

  /**
   * Runs the benchmark once and appends the result to a file.
   *
   * @param args setup, run number, rate, warm-up messages, measured messages, results file, pause
   *        log, CPU layout
   * @throws IOException if the result cannot be written
   * @throws InterruptedException if the run is interrupted
   */
  public static void main(String[] args) throws IOException, InterruptedException
  {
    String setup = args[0];
    int run = Integer.parseInt(args[1]);
    long rate = Long.parseLong(args[2]);
    long warmup = Long.parseLong(args[3]);
    long messages = Long.parseLong(args[4]);
    Path file = Path.of(args[5]);
    Path pauseLog = Path.of(args[6]);
    CpuLayout cpus = CpuLayout.parse(args[7]);

    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, warmup, messages);
    RiskHandler riskHandler = new RiskHandler(OrderFlow.limits(), OrderFlow.SYMBOLS,
        OrderFlow.MAX_OPEN_ORDERS);
    try (Pipeline pipeline = new Pipeline(new OrderFlow(SEED), riskHandler, recorder, cpus)) {
      // This thread sends the messages. It is pinned last, because on Linux the threads that a
      // pinned thread starts are pinned too.
      CpuLayout.pinCurrentThread(cpus.generator());
      new Generator(rate, System::nanoTime, pipeline::send).run(warmup + messages);
      pipeline.awaitLast();
    }

    long maxPause = PauseLog.longestPause(pauseLog, recorder.measuredFrom(), System.nanoTime());
    Histogram latency = recorder.histogram();
    BenchmarkResult result = new BenchmarkResult(setup, run, rate, cpus.label(), warmup, messages,
        recorder.accepted(), recorder.rejected(), latency.getValueAtPercentile(50),
        latency.getValueAtPercentile(99), latency.getValueAtPercentile(99.9),
        latency.getMaxValue(), maxPause, collections(), System.getProperty("bench.cpu", "unknown"),
        System.getProperty("os.name") + " " + System.getProperty("os.version"),
        System.getProperty("java.vm.name") + " " + System.getProperty("java.runtime.version"),
        flags());
    Files.writeString(file, result.toCsv() + "\n", StandardOpenOption.APPEND);
  }

  /**
   * Counts the garbage collections so far. ZGC reports its cycles and its short pauses separately.
   *
   * @return each collector's name and count
   */
  private static String collections()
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
