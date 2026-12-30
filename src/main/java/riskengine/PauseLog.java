package riskengine;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the JVM's own log of its pauses. A pause (or safepoint) is when the JVM stops every Java
 * thread, for a garbage collection or for another reason. A stall that is much longer than any
 * pause came from outside the JVM, such as the operating system.
 */
public final class PauseLog
{

  /** A pause: when it was logged, on the {@link System#nanoTime()} clock, and how long it took. */
  private static final Pattern PAUSE = Pattern
      .compile("^\\[(-?\\d+)ns\\] Safepoint .*, Total: +(\\d+) ns");

  /** Not used: this class has only static methods. */
  private PauseLog()
  {
  }

  /**
   * Returns the JVM flags that write the log. Each line starts with the time in nanoseconds.
   *
   * @param file the file to write
   * @return the flags
   */
  public static List<String> flags(Path file)
  {
    return List.of("-Xlog:gc:file=" + file + ":tn", "-Xlog:safepoint:file=" + file + ":tn");
  }

  /**
   * Finds the longest pause that overlaps a period.
   *
   * @param file the log
   * @param from start of the period, on the {@link System#nanoTime()} clock
   * @param to end of the period, on the same clock
   * @return the pause in nanoseconds, or 0 if there was none
   * @throws IOException if the log cannot be read
   */
  public static long longestPause(Path file, long from, long to) throws IOException
  {
    return longestPause(Files.readAllLines(file), from, to);
  }

  /**
   * Finds the longest pause that overlaps a period.
   *
   * @param lines the lines of the log
   * @param from start of the period, on the {@link System#nanoTime()} clock
   * @param to end of the period, on the same clock
   * @return the pause in nanoseconds, or 0 if there was none
   */
  static long longestPause(List<String> lines, long from, long to)
  {
    long longest = 0;
    for (String line : lines) {
      Matcher matcher = PAUSE.matcher(line);
      if (matcher.find()) {
        // The line is written when the pause is over.
        long end = Long.parseLong(matcher.group(1));
        long length = Long.parseLong(matcher.group(2));
        if (end - from >= 0 && end - length - to <= 0) {
          longest = Math.max(longest, length);
        }
      }
    }
    return longest;
  }
}
