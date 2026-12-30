package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/**
 * Checks that the hot path allocates nothing, by asking the JVM how many bytes the test's thread
 * has allocated. The JVM itself allocates a little the first time that code runs, so each check
 * runs the code for several rounds and needs one round with no allocation at all. Code that
 * allocates for every message allocates in every round, and always fails.
 */
@Timeout(value = 30, threadMode = SEPARATE_THREAD)
class AllocationTest
{

  /** Enough messages to fill the order table and reuse every slot of the ring buffer. */
  private static final int MESSAGES = 200_000;

  /** Most rounds before a check fails. The JVM's own allocation is over after one or two. */
  private static final int ROUNDS = 5;

  /** Counts the bytes that each thread allocates. */
  private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();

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

  /** Runs the code until a round allocates nothing on this thread, and fails if none does. */
  private static void assertAllocatesNothing(Runnable code)
  {
    long least = Long.MAX_VALUE;
    for (int round = 0; round < ROUNDS && least > 0; round++) {
      long before = THREADS.getCurrentThreadAllocatedBytes();
      code.run();
      least = Math.min(least, THREADS.getCurrentThreadAllocatedBytes() - before);
    }

    assertEquals(0, least, "bytes allocated for " + MESSAGES + " messages, in the best round");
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
