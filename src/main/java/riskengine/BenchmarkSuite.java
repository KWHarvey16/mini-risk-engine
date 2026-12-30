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

/**
 * Measures every setup several times, each run in its own JVM, and prints a summary. Settings are
 * system properties that start with {@code bench.}; the defaults are in pom.xml. This code
 * measures setups C and D with the journal added. The four setups in the spec have no journal, and
 * are measured from Git tags: A and B from {@code allocating-baseline}, C and D from
 * {@code no-allocation-baseline}.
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

  /** Not used: this class has only static methods. */
  private BenchmarkSuite()
  {
  }

  /**
   * Runs the suite.
   *
   * @param args not used
   * @throws IOException if a run cannot be started or its result cannot be read
   * @throws InterruptedException if the suite is interrupted
   */
  public static void main(String[] args) throws IOException, InterruptedException
  {
    int runs = Integer.getInteger("bench.runs");
    String warmup = System.getProperty("bench.warmup");
    String time = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HHmmss"));
    Path file = Path.of("results", "journal_" + time + ".csv");
    Files.createDirectories(file.getParent());
    Files.writeString(file, BenchmarkResult.CSV_HEADER + "\n");

    // Alternate the setups, so that a slow change in the machine affects all of them.
    String cpu = cpuName();
    for (int run = 1; run <= runs; run++) {
      for (String setup : COLLECTOR_FLAGS.keySet()) {
        startRun(setup, run, warmup, cpu, file);
      }
    }
    for (String setup : COLLECTOR_FLAGS.keySet()) {
      startRun(setup, 1, "0", cpu, file);
    }

    List<String> lines = Files.readAllLines(file);
    System.out.println();
    System.out.print(summary(
        lines.subList(1, lines.size()).stream().map(BenchmarkResult::fromCsv).toList()));
    System.out.println("Every run: " + file);
  }

  /**
   * Formats the results as a Markdown table in microseconds, with one row for each setup and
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
      String name = result.setup() + (result.warmup() == 0 ? ", no warm-up" : "");
      groups.computeIfAbsent(name, key -> new ArrayList<>()).add(result);
    }

    StringBuilder table = new StringBuilder();
    table.append(
        "| Setup | Runs | p50 (us) | p99 (us) | p99.9 (us) | max (us) | max pause (us) |\n");
    table.append("| --- | --- | --- | --- | --- | --- | --- |\n");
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
   * Runs {@link BenchmarkRun} in a new JVM and waits for it to finish. The JVM's pause log goes
   * next to the results file, and so does its journal, which is deleted after the run.
   *
   * @param setup the setup's letter
   * @param run which repetition this is
   * @param warmup messages to discard before measuring
   * @param cpu processor name, to store with the result
   * @param file the file that the run adds its result to
   * @throws IOException if the JVM cannot be started or its journal cannot be deleted
   * @throws InterruptedException if the suite is interrupted
   * @throws IllegalStateException if the run fails
   */
  private static void startRun(String setup, int run, String warmup, String cpu, Path file)
      throws IOException, InterruptedException
  {
    System.out.println("Setup " + setup + ", run " + run + ", warm-up " + warmup);
    String heap = System.getProperty(HEAP_PROPERTIES.get(setup));
    String name = file.getFileName().toString().replace(".csv", "");
    String runName = name + "_" + setup + run + (warmup.equals("0") ? "_cold" : "");
    Path pauseLog = file.resolveSibling(runName + ".log");
    Path journal = file.resolveSibling(runName + ".journal");

    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    command.addAll(COLLECTOR_FLAGS.get(setup));
    command.addAll(List.of("-Xms" + heap, "-Xmx" + heap, "-XX:+AlwaysPreTouch"));
    command.addAll(PauseLog.flags(pauseLog));
    command.addAll(List.of("-Dbench.cpu=" + cpu, "-cp", System.getProperty("java.class.path"),
        BenchmarkRun.class.getName(), setup, String.valueOf(run), System.getProperty("bench.rate"),
        warmup, System.getProperty("bench.messages"), file.toString(), pauseLog.toString(),
        journal.toString()));
    int exitCode = new ProcessBuilder(command).inheritIO().start().waitFor();
    Files.deleteIfExists(journal);
    if (exitCode != 0) {
      throw new IllegalStateException(
          "setup " + setup + ", run " + run + " failed with exit code " + exitCode);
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
