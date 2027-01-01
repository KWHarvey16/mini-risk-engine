package riskengine;

import java.util.List;

/**
 * The outcome of one run, stored as one line of a CSV file. Latencies are in nanoseconds.
 *
 * @param setup the setup's letter in the spec, such as A
 * @param run which repetition this was, starting at 1
 * @param rate messages per second
 * @param waitMode what the handler threads did while they waited, such as busy-spin
 * @param cpus the threads' CPUs, or none if they were not pinned
 * @param journalDir the folder that held the journal, or none if there was no journal
 * @param warmup messages discarded before measuring; 0 means no warm-up
 * @param messages messages measured
 * @param accepted measured messages that were accepted
 * @param rejected measured messages that were rejected
 * @param p50 median latency
 * @param p99 latency that 99% of messages did not exceed
 * @param p999 latency that 99.9% of messages did not exceed
 * @param max highest latency
 * @param maxPause longest time the JVM stopped every thread while measuring
 * @param collections garbage collections since the JVM started, by collector
 * @param cpu processor name
 * @param os operating system
 * @param jdk JVM name and version
 * @param flags JVM flags
 */
public record BenchmarkResult(String setup, int run, long rate, String waitMode, String cpus,
    String journalDir, long warmup, long messages, long accepted, long rejected, long p50, long p99,
    long p999, long max, long maxPause, String collections, String cpu, String os, String jdk,
    String flags)
{

  /** The first line of the CSV file. */
  public static final String CSV_HEADER = "setup,run,rate,wait,cpus,journal_dir,warmup,messages,"
      + "accepted,rejected,p50_ns,p99_ns,p99.9_ns,max_ns,max_pause_ns,collections,cpu,os,jdk,flags";

  /**
   * Formats the result as a line of the CSV file.
   *
   * @return the line, without a line break
   */
  public String toCsv()
  {
    List<Object> values = List.of(setup, run, rate, waitMode, cpus, clean(journalDir), warmup,
        messages, accepted, rejected, p50, p99, p999, max, maxPause, clean(collections), clean(cpu),
        clean(os), clean(jdk), clean(flags));
    return String.join(",", values.stream().map(String::valueOf).toList());
  }

  /**
   * Reads a line written by {@link #toCsv}.
   *
   * @param line the line, without a line break
   * @return the result
   */
  public static BenchmarkResult fromCsv(String line)
  {
    String[] v = line.split(",", -1);
    return new BenchmarkResult(v[0], Integer.parseInt(v[1]), Long.parseLong(v[2]), v[3],
        v[4], v[5], Long.parseLong(v[6]), Long.parseLong(v[7]), Long.parseLong(v[8]),
        Long.parseLong(v[9]), Long.parseLong(v[10]), Long.parseLong(v[11]), Long.parseLong(v[12]),
        Long.parseLong(v[13]), Long.parseLong(v[14]), v[15], v[16], v[17], v[18], v[19]);
  }

  /**
   * Replaces characters that would break the CSV format.
   *
   * @param text any text
   * @return the text without commas, quotes or line breaks
   */
  private static String clean(String text)
  {
    return text.replaceAll("[,\"\\r\\n]+", " ").strip();
  }
}
