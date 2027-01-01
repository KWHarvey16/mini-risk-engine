package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Tests how benchmark results are stored and summarized. */
class BenchmarkResultTest
{

  /** A stored result can be read back unchanged. */
  @Test
  void csvLineCanBeReadBack()
  {
    BenchmarkResult result = result("A", 1, 1_000, 5_000);

    assertEquals(result, BenchmarkResult.fromCsv(result.toCsv()));
    assertEquals(BenchmarkResult.CSV_HEADER.split(",").length, result.toCsv().split(",").length);
  }

  /** The summary has median percentiles, the highest maximums, and separate cold runs. */
  @Test
  void summaryUsesTheMedianAndTheHighestMax()
  {
    String summary = BenchmarkSuite.summary(List.of(result("A", 1_000, 3_000, 9_000),
        result("A", 1_000, 1_000, 5_000), result("A", 1_000, 2_000, 7_000),
        result("A", 0, 8_000, 8_000)));

    assertTrue(summary.contains("| A | none | 3 | 2.0 | 2.0 | 2.0 | 9.0 | 0.9 |"), summary);
    assertTrue(summary.contains("| A, no warm-up | none | 1 | 8.0 | 8.0 | 8.0 | 8.0 | 0.8 |"),
        summary);
  }

  /** Results with different CPU layouts are not mixed in one row. */
  @Test
  void summaryKeepsLayoutsApart()
  {
    BenchmarkResult unpinned = result("A", 1_000, 1_000, 5_000);
    String line = unpinned.toCsv();

    String summary = BenchmarkSuite.summary(
        List.of(unpinned, BenchmarkResult.fromCsv(line.replace("none", "0+2+4+6"))));

    assertTrue(summary.contains("| A | none | 1 |"), summary);
    assertTrue(summary.contains("| A | 0+2+4+6 | 1 |"), summary);
  }

  /** Creates a result whose percentiles are all the same. */
  private static BenchmarkResult result(String setup, long warmup, long percentile, long max)
  {
    return new BenchmarkResult(setup, 1, 100_000, "none", warmup, 10, 9, 1, percentile, percentile,
        percentile, max, max / 10, "G1 Young Generation=2", "Some CPU", "Some OS 1", "Some JVM 25",
        "-Xms1g -Xmx1g");
  }
}
