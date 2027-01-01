package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Tests what is measured, with a simulated clock. */
class LatencyRecorderTest
{

  /** The simulated time in nanoseconds. */
  private long now;

  /** Latency runs from the intended time, so a message that was sent late counts as late. */
  @Test
  void measuresFromTheIntendedTime() throws InterruptedException
  {
    LatencyRecorder recorder = new LatencyRecorder(() -> now, 0, 2);
    finish(recorder, 0, 1_000, 1_100, OrderEvent.RESULT_ACCEPT);
    assertFalse(recorder.awaitLast(0));

    finish(recorder, 1, 2_000, 2_700, OrderEvent.RESULT_REJECT_ORDER_SIZE);

    assertTrue(recorder.awaitLast(0));
    assertEquals(100, recorder.histogram().getMinValue());
    assertEquals(700, recorder.histogram().getMaxValue());
    assertEquals(1, recorder.accepted());
    assertEquals(1, recorder.rejected());
  }

  /** Nothing from the warm-up is left in the result, however slow it was. */
  @Test
  void discardsTheWarmup() throws InterruptedException
  {
    LatencyRecorder recorder = new LatencyRecorder(() -> now, 2, 1);
    finish(recorder, 0, 0, 1_000_000, OrderEvent.RESULT_ACCEPT);
    finish(recorder, 1, 0, 1_000_000, OrderEvent.RESULT_REJECT_ORDER_SIZE);
    finish(recorder, 2, 2_000_000, 2_000_500, OrderEvent.RESULT_ACCEPT);

    assertTrue(recorder.awaitLast(0));
    assertEquals(1, recorder.histogram().getTotalCount());
    assertEquals(500, recorder.histogram().getMaxValue());
    assertEquals(2_000_000, recorder.measuredFrom());
    assertEquals(1, recorder.accepted());
    assertEquals(0, recorder.rejected());
  }

  /**
   * The warm-up never touches the measured histogram, so it does not have to be cleared when
   * measuring starts. Clearing it would delay the first measured messages.
   */
  @Test
  void keepsTheWarmupOutOfTheMeasuredHistogram()
  {
    LatencyRecorder recorder = new LatencyRecorder(() -> now, 2, 1);
    finish(recorder, 0, 0, 1_000_000, OrderEvent.RESULT_ACCEPT);
    finish(recorder, 1, 0, 1_000_000, OrderEvent.RESULT_ACCEPT);

    assertEquals(0, recorder.histogram().getTotalCount());
  }

  /** Gives the recorder a message that was due and finished at the given times. */
  private void finish(LatencyRecorder recorder, long sequence, long due, long finished, byte result)
  {
    EventSlot slot = new EventSlot();
    slot.event = new OrderEvent();
    slot.event.sequence = sequence;
    slot.event.intendedTime = due;
    slot.event.result = result;
    now = finished;
    recorder.onEvent(slot, sequence, true);
  }
}
