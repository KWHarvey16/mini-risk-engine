package riskengine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A diagnostic, not a benchmark: shows when the slowest messages happen, and whether the CPUs stall
 * by themselves. It has two parts. In {@code idle}, a thread on each CPU reads the clock in a loop
 * and logs the gaps. In {@code pipeline}, the real pipeline runs, and each group of late messages
 * is logged as one stall.
 */
public final class StallProbe
{

  /** Messages in the warm-up. Stalls in this part are listed separately. */
  private static final long WARMUP = 1_000_000;

  /** Most stalls that one log can hold. */
  private static final int CAPACITY = 1_000_000;

  /** How many of the longest stalls are printed. */
  private static final int SHOWN = 15;

  /** Nanoseconds in a second. */
  private static final long SECOND = 1_000_000_000;

  /** Not used. */
  private StallProbe()
  {
  }

  /** Stalls seen by one thread. Its arrays are allocated before the run. */
  private static final class Log
  {

    /** When each stall ended, in nanoseconds since the start. */
    private final long[] times = new long[CAPACITY];

    /** How long each stall was, in nanoseconds. */
    private final long[] lengths = new long[CAPACITY];

    /** How many stalls are in the log. */
    private int size;

    /** Number of the last message that was added. */
    private long lastNumber = -2;

    /**
     * Adds a late message, unless the log is full. Late messages in a row are one stall, which
     * keeps the time and the lateness of the slowest.
     *
     * @param number the message's number
     * @param time when it was finished, in nanoseconds since the start
     * @param length how late it was, in nanoseconds
     */
    void addMessage(long number, long time, long length)
    {
      if (number != lastNumber + 1) {
        add(time, length);
      }
      else if (length > lengths[size - 1]) {
        times[size - 1] = time;
        lengths[size - 1] = length;
      }
      lastNumber = number;
    }

    /**
     * Adds a stall, unless the log is full.
     *
     * @param time when it ended, in nanoseconds since the start
     * @param length how long it was, in nanoseconds
     */
    void add(long time, long length)
    {
      if (size < CAPACITY) {
        times[size] = time;
        lengths[size] = length;
        size++;
      }
    }

    /**
     * Prints how many stalls there were and the longest ones, in the order that they happened.
     *
     * @param title what was measured
     * @param from ignore stalls before this time, in nanoseconds
     * @param to ignore stalls from this time on, in nanoseconds
     */
    void print(String title, long from, long to)
    {
      List<Integer> found = new ArrayList<>();
      int over20 = 0;
      int over50 = 0;
      for (int i = 0; i < size; i++) {
        if (times[i] >= from && times[i] < to) {
          found.add(i);
          over20 += lengths[i] > 20_000 ? 1 : 0;
          over50 += lengths[i] > 50_000 ? 1 : 0;
        }
      }
      System.out.printf("%s: %d stalls, %d over 20 us, %d over 50 us%s%n", title, found.size(),
          over20, over50, size == CAPACITY ? " (log full)" : "");
      found.sort((a, b) -> Long.compare(lengths[b], lengths[a]));
      List<Integer> longest = new ArrayList<>(found.subList(0, Math.min(SHOWN, found.size())));
      longest.sort(Integer::compare);
      for (int i : longest) {
        System.out.printf("  at %9.4f s: %8.1f us%n", times[i] / 1e9, lengths[i] / 1e3);
      }
    }
  }

  /**
   * Runs one part of the probe.
   *
   * @param args {@code idle} or {@code pipeline}; the CPUs, such as 2+3+4+5; how many seconds to
   *        measure; the shortest stall to log in microseconds; and, for the pipeline, the messages
   *        a second and a folder for the journal, or {@code none}
   * @throws Exception if the run fails
   */
  public static void main(String[] args) throws Exception
  {
    int seconds = Integer.parseInt(args[2]);
    long threshold = Long.parseLong(args[3]) * 1_000;
    List<String> before = interrupts();
    if (args[0].equals("idle")) {
      idle(args[1], seconds, threshold);
    }
    else {
      pipeline(CpuLayout.parse(args[1]), seconds, threshold, Long.parseLong(args[4]), args[5]);
    }
    printInterrupts(before, interrupts(), args[1]);
  }

  /**
   * Reads the clock in a loop on every CPU at once, and logs the gaps between readings.
   *
   * @param cpus the CPUs, separated by plus signs
   * @param seconds how long to run
   * @param threshold the shortest gap to log, in nanoseconds
   * @throws InterruptedException if this thread is interrupted
   */
  private static void idle(String cpus, int seconds, long threshold) throws InterruptedException
  {
    String[] numbers = cpus.split("\\+");
    Log[] logs = new Log[numbers.length];
    Thread[] threads = new Thread[numbers.length];
    long start = System.nanoTime();
    for (int i = 0; i < numbers.length; i++) {
      Log log = new Log();
      logs[i] = log;
      int cpu = Integer.parseInt(numbers[i]);
      threads[i] = new Thread(() -> {
        CpuLayout.pinCurrentThread(cpu);
        long last = System.nanoTime();
        while (last - start < (seconds + 2) * SECOND) {
          long now = System.nanoTime();
          if (now - last >= threshold) {
            log.add(now - start, now - last);
          }
          last = now;
        }
      });
      threads[i].start();
    }
    for (Thread thread : threads) {
      thread.join();
    }
    for (int i = 0; i < numbers.length; i++) {
      logs[i].print("CPU " + numbers[i], 2 * SECOND, Long.MAX_VALUE);
    }
  }

  /**
   * Runs the real pipeline and logs every message that took at least the threshold.
   *
   * @param cpus where the threads run
   * @param seconds how long to measure after the warm-up
   * @param threshold the shortest latency to log, in nanoseconds
   * @param rate messages a second
   * @param journalDir folder for the journal, or {@code none}
   * @throws Exception if the run fails
   */
  private static void pipeline(CpuLayout cpus, int seconds, long threshold, long rate,
      String journalDir) throws Exception
  {
    long messages = seconds * rate;
    Log log = new Log();
    long[] first = new long[1];
    long[] count = new long[1];
    // The recorder reads the clock once for each message, in order, so the count gives the
    // message's number, and from that when it was due.
    LatencyRecorder recorder = new LatencyRecorder(() -> {
      long now = System.nanoTime();
      long sinceStart = now - first[0];
      long latency = sinceStart - count[0] * SECOND / rate;
      if (latency >= threshold) {
        log.addMessage(count[0], sinceStart, latency);
      }
      count[0]++;
      return now;
    }, WARMUP, messages);
    RiskHandler riskHandler = new RiskHandler(OrderFlow.limits(), OrderFlow.SYMBOLS,
        OrderFlow.MAX_OPEN_ORDERS);
    boolean hasJournal = !journalDir.equals("none");
    Path file = hasJournal ? Path.of(journalDir, "stall-probe.journal") : null;
    try (Journal journal = hasJournal ? new Journal(file, WARMUP + messages) : null;
        Pipeline pipeline = new Pipeline(new OrderFlow(1), journal, riskHandler, recorder,
            WaitMode.parse("busy-spin"), cpus)) {
      CpuLayout.pinCurrentThread(cpus.generator());
      new Generator(rate, System::nanoTime, (sequence, due) -> {
        if (sequence == 0) {
          first[0] = due;
        }
        pipeline.send(sequence, due);
      }).run(WARMUP + messages);
      pipeline.awaitLast();
    }
    finally {
      if (hasJournal) {
        Files.deleteIfExists(file);
      }
    }
    long warmupEnd = WARMUP * SECOND / rate;
    log.print("Warm-up", 0, warmupEnd);
    log.print("Measured", warmupEnd, Long.MAX_VALUE);
    System.out.printf("p50 %.3f us, max %.1f us%n",
        recorder.histogram().getValueAtPercentile(50) / 1e3,
        recorder.histogram().getMaxValue() / 1e3);
  }

  /**
   * Reads the kernel's interrupt counts.
   *
   * @return the lines of {@code /proc/interrupts}, or nothing if it does not exist
   * @throws IOException if it cannot be read
   */
  private static List<String> interrupts() throws IOException
  {
    Path path = Path.of("/proc/interrupts");
    return Files.exists(path) ? Files.readAllLines(path) : List.of();
  }

  /**
   * Prints which interrupts each measured CPU handled during the run.
   *
   * @param before the counts at the start
   * @param after the counts at the end
   * @param cpus the CPUs, separated by plus signs
   */
  private static void printInterrupts(List<String> before, List<String> after, String cpus)
  {
    if (before.isEmpty() || before.size() != after.size()) {
      return;
    }
    List<String> header = List.of(before.get(0).trim().split("\\s+"));
    System.out.println("Interrupts during the run, by CPU (" + cpus + "):");
    for (int line = 1; line < before.size(); line++) {
      String[] old = before.get(line).trim().split("\\s+");
      String[] now = after.get(line).trim().split("\\s+");
      if (old.length <= header.size()) {
        continue; // a total for the whole machine
      }
      StringBuilder counts = new StringBuilder();
      long total = 0;
      for (String cpu : cpus.split("\\+")) {
        int column = header.indexOf("CPU" + cpu) + 1;
        long change = Long.parseLong(now[column]) - Long.parseLong(old[column]);
        counts.append(String.format("%10d", change));
        total += change;
      }
      if (total > 0) {
        String name = String.join(" ", List.of(now).subList(header.size() + 1, now.length));
        System.out.printf("  %-5s%s  %s%n", now[0], counts, name);
      }
    }
  }
}
