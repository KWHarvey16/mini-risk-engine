package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Tests the ring buffer and its handlers together, without the generator. */
@Timeout(value = 30, threadMode = SEPARATE_THREAD)
class PipelineTest
{

  /** Messages before measuring starts. */
  private static final int WARMUP = 20_000;
  /** Messages measured: several times the size of the ring buffer. */
  private static final int MEASURED = 100_000;

  /** Holds the journal. */
  @TempDir
  private Path directory;

  /** The handlers process every message once, with the same results as on a single thread. */
  @Test
  void givesTheSameResultsAsASingleThread() throws IOException, InterruptedException
  {
    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, WARMUP, MEASURED);
    Path file = directory.resolve("journal");
    try (Journal journal = new Journal(file, WARMUP + MEASURED);
        Pipeline pipeline = new Pipeline(new OrderFlow(1), journal, newHandler(), recorder)) {
      for (int i = 0; i < WARMUP + MEASURED; i++) {
        pipeline.send(i, System.nanoTime());
      }
      pipeline.awaitLast();
    }

    OrderFlow flow = new OrderFlow(1);
    RiskHandler handler = newHandler();
    OrderEvent event = new OrderEvent();
    long accepted = 0;
    for (int i = 0; i < WARMUP + MEASURED; i++) {
      flow.next(event);
      handler.onEvent(event);
      if (i >= WARMUP && event.result == OrderEvent.RESULT_ACCEPT) {
        accepted++;
      }
    }
    assertEquals(accepted, recorder.accepted());
    assertEquals(MEASURED - accepted, recorder.rejected());
    assertEquals(MEASURED, recorder.histogram().getTotalCount());
    assertTrue(recorder.histogram().getMaxValue() > 0);
    assertEquals(WARMUP + MEASURED, Journal.replay(file, ignored -> {
    }), "events in the journal");
  }

  /** An exception in a handler is reported instead of giving a result or hanging. */
  @Test
  void reportsAnExceptionInAHandler() throws IOException
  {
    RiskHandler tooFewClients = new RiskHandler(new RiskLimits(1), OrderFlow.SYMBOLS, 1);
    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, 0, 100);
    try (Journal journal = new Journal(directory.resolve("journal"), 100);
        Pipeline pipeline = new Pipeline(new OrderFlow(1), journal, tooFewClients, recorder)) {
      for (int i = 0; i < 100; i++) {
        pipeline.send(i, System.nanoTime());
      }

      Throwable thrown = assertThrows(IllegalStateException.class, pipeline::awaitLast);
      assertInstanceOf(ArrayIndexOutOfBoundsException.class, thrown.getCause());
    }
  }

  /** A journal that is too small makes the run fail. */
  @Test
  void reportsAFullJournal() throws IOException
  {
    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, 0, 100);
    try (Journal journal = new Journal(directory.resolve("journal"), 99);
        Pipeline pipeline = new Pipeline(new OrderFlow(1), journal, newHandler(), recorder)) {
      for (int i = 0; i < 100; i++) {
        pipeline.send(i, System.nanoTime());
      }

      assertThrows(IllegalStateException.class, pipeline::awaitLast);
    }
  }

  /** Creates a handler that suits the order flow. */
  private static RiskHandler newHandler()
  {
    return new RiskHandler(OrderFlow.limits(), OrderFlow.SYMBOLS, OrderFlow.MAX_OPEN_ORDERS);
  }
}
