package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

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

    String warm = "| A | 100000 | yielding | none | results | 3 |";
    String cold = "| A, no warm-up | 100000 | yielding | none | results | 1 |";
    assertTrue(summary.contains(warm + " 2.0 | 2.0 | 2.0 | 9.0 | 0.9 |"), summary);
    assertTrue(summary.contains(cold + " 8.0 | 8.0 | 8.0 | 8.0 | 0.8 |"), summary);
  }

  /** Results with different settings are not mixed in one row. */
  @Test
  void summaryKeepsVariantsApart()
  {
    BenchmarkResult first = result("C", 1_000, 1_000, 5_000);
    String line = first.toCsv();

    String summary = BenchmarkSuite.summary(
        List.of(first, BenchmarkResult.fromCsv(line.replace("100000", "200000")),
            BenchmarkResult.fromCsv(line.replace("yielding", "blocking")),
            BenchmarkResult.fromCsv(line.replace("none", "0+2+4+6")),
            BenchmarkResult.fromCsv(line.replace("results", "/dev/shm"))));

    assertTrue(summary.contains("| C | 100000 | yielding | none | results | 1 |"), summary);
    assertTrue(summary.contains("| C | 200000 | yielding | none | results | 1 |"), summary);
    assertTrue(summary.contains("| C | 100000 | blocking | none | results | 1 |"), summary);
    assertTrue(summary.contains("| C | 100000 | yielding | 0+2+4+6 | results | 1 |"), summary);
    assertTrue(summary.contains("| C | 100000 | yielding | none | /dev/shm | 1 |"), summary);
  }

  /** Every combination is measured, and both setups with the first settings come first. */
  @Test
  void variantsAreEveryCombination()
  {
    List<BenchmarkSuite.Variant> variants = BenchmarkSuite.variants("C,D", "1000,2000",
        "busy-spin,sleeping,blocking", "none,0+2+4+6", "results,/dev/shm");

    assertEquals(2 * 2 * 3 * 2 * 2, variants.size());
    assertEquals(variants.size(), Set.copyOf(variants).size());
    assertEquals(
        List.of(new BenchmarkSuite.Variant("C", 1_000, WaitMode.BUSY_SPIN, CpuLayout.UNPINNED,
            "results"),
            new BenchmarkSuite.Variant("D", 1_000, WaitMode.BUSY_SPIN, CpuLayout.UNPINNED,
                "results")),
        variants.subList(0, 2));
  }

  /** Only the chosen setups are measured. */
  @Test
  void variantsCanHaveOneSetup()
  {
    List<BenchmarkSuite.Variant> variants = BenchmarkSuite.variants("D", "1000,2000", "busy-spin",
        "none", "none");

    assertEquals(List.of("D", "D"), variants.stream().map(BenchmarkSuite.Variant::setup).toList());
  }

  /** A setup that this code cannot measure is reported. */
  @ParameterizedTest
  @ValueSource(strings = { "", "A", "d", "C,", "C, D" })
  void rejectsAnUnknownSetup(String setups)
  {
    assertThrows(IllegalArgumentException.class,
        () -> BenchmarkSuite.variants(setups, "1000", "busy-spin", "none", "none"));
  }

  /** Creates a result whose percentiles are all the same. */
  private static BenchmarkResult result(String setup, long warmup, long percentile, long max)
  {
    return new BenchmarkResult(setup, 1, 100_000, "yielding", "none", "results", warmup, 10, 9, 1,
        percentile,
        percentile,
        percentile, max, max / 10, "G1 Young Generation=2", "Some CPU", "Some OS 1", "Some JVM 25",
        "-Xms1g -Xmx1g");
  }
}
