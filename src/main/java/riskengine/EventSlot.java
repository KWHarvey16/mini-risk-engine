package riskengine;

/**
 * One slot of the ring buffer. The baseline puts a new event in it for every message, so that the
 * cost of allocation can be measured.
 */
public final class EventSlot
{

  /** The message in this slot, replaced each time the slot is reused. */
  public OrderEvent event;
}
