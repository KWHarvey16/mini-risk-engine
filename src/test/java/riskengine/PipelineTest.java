package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Tests the ring buffer and its handlers together, without the generator. */
@Timeout(value = 30, threadMode = SEPARATE_THREAD)
class PipelineTest
{

  /** Messages before measuring starts. */
  private static final int WARMUP = 20_000;
  /** Messages measured: several times the size of the ring buffer. */
  private static final int MEASURED = 100_000;

  /** The handlers process every message once, with the same results as on a single thread. */
  @Test
  void givesTheSameResultsAsASingleThread() throws InterruptedException
  {
    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, WARMUP, MEASURED);
    try (Pipeline pipeline = new Pipeline(new OrderFlow(1), newHandler(), recorder)) {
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
  }

  /** An exception in a handler is reported instead of giving a result or hanging. */
  @Test
  void reportsAnExceptionInAHandler()
  {
    RiskHandler tooFewClients = new RiskHandler(new RiskLimits(1), OrderFlow.SYMBOLS, 1);
    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, 0, 100);
    try (Pipeline pipeline = new Pipeline(new OrderFlow(1), tooFewClients, recorder)) {
      for (int i = 0; i < 100; i++) {
        pipeline.send(i, System.nanoTime());
      }

      Throwable thrown = assertThrows(IllegalStateException.class, pipeline::awaitLast);
      assertInstanceOf(ArrayIndexOutOfBoundsException.class, thrown.getCause());
    }
  }

  /** The recorder's thread, the last to start, runs on the last CPU in the layout. */
  @Test
  void pinsTheHandlerThreads() throws InterruptedException
  {
    assumeTrue(CpuPinningTest.isSupported() && Runtime.getRuntime().availableProcessors() >= 4);
    AtomicInteger cpu = new AtomicInteger(-1);
    LatencyRecorder recorder = new LatencyRecorder(() -> {
      cpu.set(CpuPinningTest.currentCpu());
      return System.nanoTime();
    }, 0, 1);
    try (Pipeline pipeline = new Pipeline(new OrderFlow(1), newHandler(), recorder,
        new CpuLayout(0, 1, 2, 3))) {
      pipeline.send(0, System.nanoTime());
      pipeline.awaitLast();
    }

    assertEquals(3, cpu.get());
  }

  /** A CPU that does not exist is reported before any message is sent. */
  @Test
  void reportsACpuThatDoesNotExist()
  {
    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, 0, 1);

    assertThrows(IllegalStateException.class, () -> new Pipeline(new OrderFlow(1), newHandler(),
        recorder, new CpuLayout(0, 1, 9_999, 3)));
  }

  /** Creates a handler that suits the order flow. */
  private static RiskHandler newHandler()
  {
    return new RiskHandler(OrderFlow.limits(), OrderFlow.SYMBOLS, OrderFlow.MAX_OPEN_ORDERS);
  }
}
