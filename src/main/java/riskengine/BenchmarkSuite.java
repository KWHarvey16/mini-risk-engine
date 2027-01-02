package riskengine;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToLongFunction;
import riskengine.aeron.RoundTripRun;

/**
 * Measures every setup several times, each run in its own JVM, and prints a summary. Settings are
 * system properties that start with {@code bench.}; the defaults are in pom.xml. The setup, rate,
 * wait mode, CPUs and journal folder can each be a list separated by commas, and every combination
 * is measured.
 *
 * <p>This code measures setups C and D with the journal added, unless its folder is "none". The
 * four setups in the spec have no journal, and are measured from Git tags: A and B from
 * {@code allocating-baseline-4}, C and D from {@code no-allocation-baseline-4}.
 *
 * <p>With {@code bench.transport} set to "aeron", the generator has a process of its own and the
 * latency is a round trip: see {@link RoundTripRun}. The CPUs are then the engine's, and
 * {@code bench.clientCpus} has those of the generator's process. Results go to files that start
 * with {@code aeron_}.
 *
 * <p>With {@code bench.jfr} set to true, each JVM also makes a Flight Recorder file. Recording
 * slows the run and allocates memory of its own, so those results go to files that start with
 * {@code jfr_}, and are only for finding out what happened.
 */
public final class BenchmarkSuite
{

  /** The flags that select each setup's garbage collector, by the setup's letter in the spec. */
  private static final Map<String, List<String>> COLLECTOR_FLAGS = new LinkedHashMap<>();

  /**
   * The property that sets each setup's heap size. Epsilon's heap is small, so that even one small
   * object per message fills it.
   */
  private static final Map<String, String> HEAP_PROPERTIES = Map.of("C", "bench.heap", "D",
      "bench.epsilonHeap");

  static {
    COLLECTOR_FLAGS.put("C", List.of("-XX:+UseG1GC"));
    // Epsilon never frees memory. If the hot path allocates, the JVM stops as soon as it runs out.
    COLLECTOR_FLAGS.put("D", List.of("-XX:+UnlockExperimentalVMOptions", "-XX:+UseEpsilonGC",
        "-XX:+ExitOnOutOfMemoryError"));
  }

  /** The {@code bench.transport} that keeps everything in one process. */
  private static final String RING = "ring";

  /** The {@code bench.transport} that gives the generator its own process. */
  private static final String AERON = "aeron";

  /**
   * One combination of the settings that can be lists.
   *
   * @param setup the setup's letter
   * @param rate messages per second
   * @param waitMode what the handler threads do while they wait
   * @param cpus where the threads run
   * @param journalDir the folder for the journal, or "none" for no journal
   */
  record Variant(String setup, long rate, WaitMode waitMode, CpuLayout cpus, String journalDir)
  {
  }

  /** Not used: this class has only static methods. */
  private BenchmarkSuite()
  {
  }

  /**
   * Runs the suite.
   *
   * @param args not used
   * @throws IOException if a run cannot be started or its result cannot be read
   * @throws IllegalArgumentException if a setting cannot be read or a journal folder is missing
   * @throws InterruptedException if the suite is interrupted
   */
  public static void main(String[] args) throws IOException, InterruptedException
  {
    int runs = Integer.getInteger("bench.runs");
    String warmup = System.getProperty("bench.warmup");
    // Read before anything runs, so that a mistake in a setting is reported at once.
    List<Variant> variants = variants(System.getProperty("bench.setups"),
        System.getProperty("bench.rate"),
        System.getProperty("bench.wait"), System.getProperty("bench.cpus"),
        System.getProperty("bench.journalDir"));
    String transport = System.getProperty("bench.transport");
    if (!transport.equals(RING) && !transport.equals(AERON)) {
      throw new IllegalArgumentException("unknown transport: " + transport);
    }
    boolean aeron = transport.equals(AERON);
    ClientCpus clientCpus = ClientCpus.parse(System.getProperty("bench.clientCpus"));
    if (!aeron && !clientCpus.equals(ClientCpus.UNPINNED)) {
      throw new IllegalArgumentException("bench.clientCpus needs bench.transport=aeron");
    }
    for (Variant variant : variants) {
      clientCpus.requireSeparateFrom(variant.cpus());
    }
    String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss"));
    Path file = Path.of("results",
        (Boolean.getBoolean("bench.jfr") ? "jfr_" : aeron ? "aeron_" : "journal_") + time
            + ".csv");
    Files.createDirectories(file.getParent());
    for (Variant variant : variants) {
      if (!variant.journalDir().equals(RunSettings.NO_JOURNAL)
          && !Files.isDirectory(Path.of(variant.journalDir()))) {
        throw new IllegalArgumentException("no such folder: " + variant.journalDir());
      }
    }
    Files.writeString(file, BenchmarkResult.CSV_HEADER + "\n");

    // Alternate the variants, so that a slow change in the machine affects all of them.
    String cpu = cpuName();
    for (int run = 1; run <= runs; run++) {
      for (Variant variant : variants) {
        startRun(variant, run, warmup, cpu, file);
      }
    }
    // Without a warm-up, measure each setup only with the first of each setting.
    int setups = System.getProperty("bench.setups").split(",", -1).length;
    for (Variant variant : variants.subList(0, setups)) {
      startRun(variant, 1, "0", cpu, file);
    }

    List<String> lines = Files.readAllLines(file);
    System.out.println();
    System.out.print(summary(
        lines.subList(1, lines.size()).stream().map(BenchmarkResult::fromCsv).toList()));
    System.out.println("Every run: " + file);
  }

  /**
   * Lists every combination of the settings. The setups change fastest, so the first few variants
   * are all the setups with the first of each setting.
   *
   * @param setups letters of setups, separated by commas
   * @param rates messages per second, separated by commas
   * @param waitModes labels of wait modes, separated by commas
   * @param cpus labels of CPU layouts, separated by commas
   * @param journalDirs folders for the journal or "none", separated by commas
   * @return the variants, in the order to measure them
   * @throws IllegalArgumentException if a setting cannot be read
   */
  static List<Variant> variants(String setups, String rates, String waitModes, String cpus,
      String journalDirs)
  {
    List<String> setupList = List.of(setups.split(",", -1));
    for (String setup : setupList) {
      if (!COLLECTOR_FLAGS.containsKey(setup)) {
        throw new IllegalArgumentException(
            "setups must be from " + COLLECTOR_FLAGS.keySet() + ", but were " + setups);
      }
    }
    List<Variant> variants = new ArrayList<>();
    for (String rate : rates.split(",", -1)) {
      for (String waitMode : waitModes.split(",", -1)) {
        for (String layout : cpus.split(",", -1)) {
          for (String journalDir : journalDirs.split(",", -1)) {
            for (String setup : setupList) {
              variants.add(new Variant(setup, Long.parseLong(rate), WaitMode.parse(waitMode),
                  CpuLayout.parse(layout), journalDir));
            }
          }
        }
      }
    }
    return variants;
  }

  /**
   * Formats the results as a Markdown table in microseconds, with one row for each variant and
   * warm-up. Percentiles are the median over the runs. Max latency and max pause are the highest of
   * all runs, and may come from different runs.
   *
   * @param results the results of every run
   * @return the table
   */
  static String summary(List<BenchmarkResult> results)
  {
    Map<String, List<BenchmarkResult>> groups = new LinkedHashMap<>();
    for (BenchmarkResult result : results) {
      String name = String.join(" | ",
          result.setup() + (result.warmup() == 0 ? ", no warm-up" : ""),
          String.valueOf(result.rate()), result.waitMode(), result.cpus(),
          result.journalDir());
      groups.computeIfAbsent(name, key -> new ArrayList<>()).add(result);
    }

    StringBuilder table = new StringBuilder();
    table.append(
        "| Setup | Rate | Wait | CPUs | Journal | Runs | p50 (us) | p99 (us) | p99.9 (us) |"
            + " max (us) | max pause (us) |\n");
    table.append("| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |\n");
    groups.forEach((name, group) -> {
      long max = group.stream().mapToLong(BenchmarkResult::max).max().orElseThrow();
      long maxPause = group.stream().mapToLong(BenchmarkResult::maxPause).max().orElseThrow();
      table.append(
          String.format("| %s | %d | %.1f | %.1f | %.1f | %.1f | %.1f |%n", name, group.size(),
              median(group, BenchmarkResult::p50) / 1e3, median(group, BenchmarkResult::p99) / 1e3,
              median(group, BenchmarkResult::p999) / 1e3, max / 1e3, maxPause / 1e3));
    });
    return table.toString();
  }

  /**
   * Finds the middle value, or the higher of the two middle values.
   *
   * @param results at least one result
   * @param field the value to compare
   * @return the median
   */
  private static long median(List<BenchmarkResult> results, ToLongFunction<BenchmarkResult> field)
  {
    long[] sorted = results.stream().mapToLong(field).sorted().toArray();
    return sorted[sorted.length / 2];
  }

  /**
   * Runs {@link BenchmarkRun} or {@link RoundTripRun} in a new JVM and waits for it to finish. The
   * JVM's pause log and any Flight Recorder file go next to the results file. Its journal goes to
   * the variant's folder, and is deleted after the run.
   *
   * @param variant the settings to measure
   * @param run which repetition this is
   * @param warmup messages to discard before measuring
   * @param cpu processor name, to store with the result
   * @param file the file that the run adds its result to
   * @throws IOException if the JVM cannot be started or its journal cannot be deleted
   * @throws InterruptedException if the suite is interrupted
   * @throws IllegalStateException if the run fails
   */
  private static void startRun(Variant variant, int run, String warmup, String cpu, Path file)
      throws IOException, InterruptedException
  {
    String setup = variant.setup();
    String description = String.join("_", setup, String.valueOf(variant.rate()),
        variant.waitMode().label(), variant.cpus().label(),
        variant.journalDir().replaceAll("[^A-Za-z0-9]+", "-"), String.valueOf(run));
    System.out.println("Run " + description + ", warm-up " + warmup);
    String heap = System.getProperty(HEAP_PROPERTIES.get(setup));
    String name = file.getFileName().toString().replace(".csv", "");
    String runName = name + "_" + description + (warmup.equals("0") ? "_cold" : "");
    Path pauseLog = file.resolveSibling(runName + ".log");
    Path journal = Path.of(variant.journalDir(), runName + ".journal");

    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(COLLECTOR_FLAGS.get(setup));
    command.addAll(List.of("-Xms" + heap, "-Xmx" + heap, "-XX:+AlwaysPreTouch"));
    command.addAll(PauseLog.flags(pauseLog));
    if (Boolean.getBoolean("bench.jfr")) {
      Path recording = file.resolveSibling(runName + ".jfr");
      command.add("-XX:StartFlightRecording=settings=profile,filename=" + recording);
    }
    command.add("--enable-native-access=ALL-UNNAMED"); // Pinning calls the operating system.
    boolean aeron = System.getProperty("bench.transport").equals(AERON);
    if (aeron) {
      // Aeron's buffers use an internal class of the JDK, which it does not open to other code.
      command.add("--add-exports=java.base/jdk.internal.misc=ALL-UNNAMED");
    }
    command.addAll(List.of("-Dbench.cpu=" + cpu, "-cp", System.getProperty("java.class.path"),
        (aeron ? RoundTripRun.class : BenchmarkRun.class).getName(), setup, String.valueOf(run),
        String.valueOf(variant.rate()),
        warmup, System.getProperty("bench.messages"), file.toString(), pauseLog.toString(),
        journal.toString(), variant.waitMode().label(), variant.cpus().label(),
        variant.journalDir()));
    if (aeron) {
      command.add(System.getProperty("bench.clientCpus"));
    }
    int exitCode = new ProcessBuilder(command).inheritIO().start().waitFor();
    Files.deleteIfExists(journal);
    if (exitCode != 0) {
      throw new IllegalStateException(
          "run " + description + " failed with exit code " + exitCode);
    }
  }

  /**
   * Asks the operating system for the processor's name.
   *
   * @return the name, or "unknown"
   * @throws IOException if the name cannot be read
   */
  private static String cpuName() throws IOException
  {
    Path cpuInfo = Path.of("/proc/cpuinfo");
    if (Files.exists(cpuInfo)) {
      return Files.readAllLines(cpuInfo).stream().filter(line -> line.startsWith("model name"))
          .map(line -> line.substring(line.indexOf(':') + 1).strip()).findFirst()
          .orElse("unknown");
    }
    if (System.getProperty("os.name").startsWith("Windows")) {
      String key = "HKLM\\HARDWARE\\DESCRIPTION\\System\\CentralProcessor\\0";
      Process process = new ProcessBuilder("reg", "query", key, "/v", "ProcessorNameString")
          .start();
      try (BufferedReader reader = process.inputReader()) {
        return reader.lines().filter(line -> line.contains("REG_SZ"))
            .map(line -> line.substring(line.indexOf("REG_SZ") + 6).strip()).findFirst()
            .orElse("unknown");
      }
    }
    return "unknown";
  }
}
