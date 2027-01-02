package riskengine;

/** Decides what the next message in the ring buffer contains. */
@FunctionalInterface
public interface EventSource
{

  /**
   * Fills in the next event. Sequence, intended time and result are left alone.
   *
   * @param event the event to overwrite
   */
  void next(OrderEvent event);
}
