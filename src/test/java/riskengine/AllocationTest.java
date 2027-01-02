package riskengine;

import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;
import static riskengine.Allocations.MESSAGES;
import static riskengine.Allocations.ROUNDS;
import static riskengine.Allocations.assertAllocatesNothing;

import java.io.IOException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Checks that the hot path allocates nothing. {@link Allocations} explains how. */
@Timeout(value = 30, threadMode = SEPARATE_THREAD)
class AllocationTest
{

  /** Holds the journal. */
  @TempDir
  private Path directory;

  /** Creating the simulated orders allocates nothing. */
  @Test
  void orderFlowAllocatesNothing()
  {
    OrderFlow flow = new OrderFlow(1);
    OrderEvent event = new OrderEvent();

    assertAllocatesNothing(() -> {
      for (int i = 0; i < MESSAGES; i++) {
        flow.next(event);
      }
    });
  }

  /** Adding events to the journal allocates nothing. */
  @Test
  void journalAllocatesNothing() throws IOException
  {
    OrderEvent event = new OrderEvent();
    try (Journal journal = newJournal()) {
      assertAllocatesNothing(() -> {
        for (int i = 0; i < MESSAGES; i++) {
          journal.append(event);
        }
      });
    }
  }

  /** Checking new orders, fills and cancels allocates nothing. */
  @Test
  void riskHandlerAllocatesNothing()
  {
    OrderFlow flow = new OrderFlow(1);
    RiskHandler handler = newHandler();
    OrderEvent event = new OrderEvent();

    assertAllocatesNothing(() -> {
      for (int i = 0; i < MESSAGES; i++) {
        flow.next(event);
        handler.onEvent(event);
      }
    });
  }

  /** Recording a result allocates nothing. */
  @Test
  void latencyRecorderAllocatesNothing()
  {
    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, 0, Long.MAX_VALUE);
    OrderEvent event = new OrderEvent();
    event.sequence = 1;

    assertAllocatesNothing(() -> {
      for (int i = 0; i < MESSAGES; i++) {
        event.intendedTime = System.nanoTime();
        recorder.onEvent(event, i, true);
      }
    });
  }

  /** Publishing to the ring buffer allocates nothing on the sending thread. */
  @Test
  void sendAllocatesNothing() throws IOException
  {
    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, 0, Long.MAX_VALUE);
    try (Journal journal = newJournal();
        Pipeline pipeline = new Pipeline(new OrderFlow(1), journal, newHandler(), recorder)) {
      assertAllocatesNothing(() -> {
        for (int i = 0; i < MESSAGES; i++) {
          pipeline.send(i, System.nanoTime());
        }
      });
    }
  }

  /** Creates a journal with room for every round. */
  private Journal newJournal() throws IOException
  {
    return new Journal(directory.resolve("journal"), (long) MESSAGES * ROUNDS);
  }

  /** Creates a handler that suits the order flow. */
  private static RiskHandler newHandler()
  {
    return new RiskHandler(OrderFlow.limits(), OrderFlow.SYMBOLS, OrderFlow.MAX_OPEN_ORDERS);
  }
}
