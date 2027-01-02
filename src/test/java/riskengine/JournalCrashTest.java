package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

import java.io.BufferedReader;
import java.io.IOException;
import java.lang.ProcessBuilder.Redirect;
import java.nio.file.Path;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Kills a JVM in the middle of a run, then replays its journal. The order flow is repeatable, so
 * the test knows which events the journal should hold and what state they should give.
 */
@Timeout(value = 60, threadMode = SEPARATE_THREAD)
class JournalCrashTest
{

  /** Decides the events, in both JVMs. */
  private static final long SEED = 1;
  /** Messages per second. */
  private static final long RATE = 100_000;
  /** Messages in a run that is not killed: 20 seconds' worth. */
  private static final long CAPACITY = 2_000_000;
  /** What the other JVM prints when it is time to kill it. */
  private static final String READY = "ready";

  /** Holds the journal. */
  @TempDir
  private Path directory;

  /** Replaying gives exactly the state that the events in the journal should give. */
  @ParameterizedTest(name = "killed after {0} messages")
  @ValueSource(longs = { 1, 50_000, 300_000 })
  void replayAfterAKillRebuildsTheState(long processed) throws IOException, InterruptedException
  {
    Path file = directory.resolve("journal");
    runAndKill(file, processed);

    OrderFlow flow = new OrderFlow(SEED);
    OrderEvent expectedEvent = new OrderEvent();
    RiskHandler expected = newHandler();
    RiskHandler rebuilt = newHandler();
    long count = Journal.replay(file, event -> {
      flow.next(expectedEvent);
      assertSameInput(expectedEvent, event);
      expected.onEvent(expectedEvent);
      rebuilt.onEvent(event);
      assertEquals(expectedEvent.result, event.result, "result at " + event.sequence);
      expectedEvent.sequence++;
    });

    assertTrue(count >= processed, "only " + count + " events, but " + processed + " were handled");
    assertTrue(count < CAPACITY, "the run finished before it was killed");
    assertSameState(expected, rebuilt, count);
  }

  /** Runs {@link Victim} in a new JVM, and kills it once the last handler has seen the messages. */
  private static void runAndKill(Path file, long processed) throws IOException, InterruptedException
  {
    // Errors are kept apart because Java prints a note there if JDK_JAVA_OPTIONS is set.
    Process process = new ProcessBuilder(
        Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
        System.getProperty("java.class.path"), Victim.class.getName(), file.toString(),
        String.valueOf(processed)).redirectError(Redirect.INHERIT).start();
    try (BufferedReader output = process.inputReader()) {
      assertEquals(READY, output.readLine());
    }
    finally {
      process.destroyForcibly().waitFor();
    }
  }

  /** Checks every input field except the intended time, which depends on the other JVM's clock. */
  private static void assertSameInput(OrderEvent expected, OrderEvent actual)
  {
    String at = " at " + expected.sequence;
    assertEquals(expected.sequence, actual.sequence, "sequence" + at);
    assertEquals(expected.type, actual.type, "type" + at);
    assertEquals(expected.orderId, actual.orderId, "order ID" + at);
    assertEquals(expected.clientId, actual.clientId, "client" + at);
    assertEquals(expected.symbolId, actual.symbolId, "symbol" + at);
    assertEquals(expected.side, actual.side, "side" + at);
    assertEquals(expected.quantity, actual.quantity, "quantity" + at);
    assertEquals(expected.price, actual.price, "price" + at);
  }

  /**
   * Checks that two handlers have the same positions, exposure and open orders. Open orders are not
   * visible from outside, so this fills one share of every order that could be open and cancels the
   * rest, which must have the same effect on both handlers.
   */
  private static void assertSameState(RiskHandler expected, RiskHandler actual, long lastOrderId)
  {
    assertSameTotals(expected, actual, "after the replay");

    int open = 0;
    for (long orderId = 1; orderId <= lastOrderId; orderId++) {
      byte filled = send(expected, OrderEvent.TYPE_FILL, orderId);
      assertEquals(filled, send(actual, OrderEvent.TYPE_FILL, orderId), "fill of " + orderId);
      if (filled == OrderEvent.RESULT_ACCEPT) {
        open++;
        assertSameTotals(expected, actual, "after a fill of order " + orderId);
      }
      byte cancelled = send(expected, OrderEvent.TYPE_CANCEL, orderId);
      assertEquals(cancelled, send(actual, OrderEvent.TYPE_CANCEL, orderId),
          "cancel of " + orderId);
      if (cancelled == OrderEvent.RESULT_ACCEPT) {
        assertSameTotals(expected, actual, "after a cancel of order " + orderId);
      }
    }
    assertTrue(open > 0, "no orders were open, so the check proves little");
    for (int client = 0; client < OrderFlow.CLIENTS; client++) {
      assertEquals(0, actual.exposure(client), "exposure of " + client + " with no open orders");
    }
  }

  /** Checks every position and every client's exposure. */
  private static void assertSameTotals(RiskHandler expected, RiskHandler actual, String when)
  {
    for (int client = 0; client < OrderFlow.CLIENTS; client++) {
      assertEquals(expected.exposure(client), actual.exposure(client), when);
      for (int symbol = 0; symbol < OrderFlow.SYMBOLS; symbol++) {
        assertEquals(expected.position(client, symbol), actual.position(client, symbol), when);
      }
    }
  }

  /** Sends a fill of one share or a cancel, and returns the result. */
  private static byte send(RiskHandler handler, byte type, long orderId)
  {
    OrderEvent event = new OrderEvent();
    event.type = type;
    event.orderId = orderId;
    event.quantity = 1;
    handler.onEvent(event);
    return event.result;
  }

  /** Creates a handler that suits the order flow. */
  private static RiskHandler newHandler()
  {
    return new RiskHandler(OrderFlow.limits(), OrderFlow.SYMBOLS, OrderFlow.MAX_OPEN_ORDERS);
  }

  /** The program that gets killed: the whole pipeline, with the generator. */
  static final class Victim
  {

    /** Runs the pipeline. The arguments are the journal file and when to report. */
    public static void main(String[] args) throws IOException, InterruptedException
    {
      LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, 0, Long.parseLong(args[1]));
      try (Journal journal = new Journal(Path.of(args[0]), CAPACITY);
          Pipeline pipeline = new Pipeline(new OrderFlow(SEED), journal, newHandler(), recorder)) {
        Thread generator = new Thread(
            () -> new Generator(RATE, System::nanoTime, pipeline::send).run(CAPACITY));
        generator.setDaemon(true);
        generator.start();
        pipeline.awaitLast();
        System.out.println(READY);
        generator.join();
      }
    }
  }
}
