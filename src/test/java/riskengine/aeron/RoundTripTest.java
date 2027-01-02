package riskengine.aeron;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import riskengine.BenchmarkResult;
import riskengine.Journal;
import riskengine.OrderEvent;
import riskengine.OrderFlow;
import riskengine.RiskHandler;
import riskengine.RunSettings;

/** Runs the generator in this JVM and the engine in another one. */
@Timeout(value = 60, threadMode = SEPARATE_THREAD)
class RoundTripTest
{

  /** Messages per second. */
  private static final int RATE = 100_000;
  /** Messages before measuring starts. */
  private static final int WARMUP = 20_000;
  /** Messages measured. */
  private static final int MEASURED = 100_000;

  /** Holds the results, logs and journal. */
  @TempDir
  private Path directory;

  /** Creates the files that the suite and the JVM flags would create. */
  @BeforeEach
  void createFiles() throws IOException
  {
    Files.createFile(file("results.csv"));
    Files.createFile(file("run.log"));
    Files.createFile(file("run_engine.log"));
  }

  /** Every reply comes back, with the same results as on a single thread. */
  @Test
  void givesTheSameResultsAsASingleThread() throws IOException, InterruptedException
  {
    RoundTripRun.main(args(directory.toString()));

    List<String> lines = Files.readAllLines(file("results.csv"));
    assertEquals(1, lines.size());
    BenchmarkResult result = BenchmarkResult.fromCsv(lines.getFirst());
    long accepted = acceptedOnASingleThread();
    assertEquals(accepted, result.accepted());
    assertEquals(MEASURED - accepted, result.rejected());
    assertEquals("none/none", result.cpus());
    assertTrue(result.p50() > 0 && result.p50() <= result.max(), "p50 was " + result.p50());
    assertTrue(result.collections().matches("generator: .+=\\d+; engine: .+=\\d+"),
        result.collections());
  }

  /** The engine's journal has every order, exactly as the generator sent it. */
  @Test
  void journalsEveryOrder() throws IOException, InterruptedException
  {
    RoundTripRun.main(args(directory.toString()));

    OrderFlow flow = new OrderFlow(RunSettings.SEED);
    OrderEvent expected = new OrderEvent();
    long count = Journal.replay(file("journal"), actual -> {
      flow.next(expected);
      assertEquals(expected.sequence, actual.sequence);
      assertEquals(expected.type, actual.type);
      assertEquals(expected.orderId, actual.orderId);
      assertEquals(expected.clientId, actual.clientId);
      assertEquals(expected.symbolId, actual.symbolId);
      assertEquals(expected.side, actual.side);
      assertEquals(expected.quantity, actual.quantity);
      assertEquals(expected.price, actual.price);
      expected.sequence++;
    });
    assertEquals(WARMUP + MEASURED, count);
  }

  /** An engine that cannot start is reported instead of waiting for it for ever. */
  @Test
  void reportsAnEngineThatFails() throws IOException
  {
    Files.createFile(file("journal")); // A journal is never overwritten.

    assertThrows(IllegalStateException.class,
        () -> RoundTripRun.main(args(directory.toString())));
    assertEquals(0, Files.size(file("results.csv")), "a failed run must not give a result");
  }

  /** Counts the measured messages that are accepted when one thread handles them all. */
  private static long acceptedOnASingleThread()
  {
    OrderFlow flow = new OrderFlow(RunSettings.SEED);
    RiskHandler handler = RunSettings.createRiskHandler();
    OrderEvent event = new OrderEvent();
    long accepted = 0;
    for (int i = 0; i < WARMUP + MEASURED; i++) {
      flow.next(event);
      handler.onEvent(event);
      if (i >= WARMUP && event.result == OrderEvent.RESULT_ACCEPT) {
        accepted++;
      }
    }
    return accepted;
  }

  /**
   * Creates the program's arguments. The handlers yield, so that the test also works on a machine
   * with few cores.
   */
  private String[] args(String journalDir)
  {
    return new String[] { "C", "1", String.valueOf(RATE), String.valueOf(WARMUP),
        String.valueOf(MEASURED), file("results.csv").toString(), file("run.log").toString(),
        file("journal").toString(), "yielding", "none", journalDir, "none" };
  }

  /** Finds a file in the test's folder. */
  private Path file(String name)
  {
    return directory.resolve(name);
  }
}
