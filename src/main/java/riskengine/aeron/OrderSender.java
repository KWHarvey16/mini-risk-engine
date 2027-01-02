package riskengine.aeron;

import io.aeron.ExclusivePublication;
import io.aeron.logbuffer.BufferClaim;
import riskengine.EventSource;
import riskengine.Generator;
import riskengine.OrderEvent;

/** Sends the generator's messages to the engine's process. Only one thread may use it. */
final class OrderSender implements Generator.Sink
{

  /** Decides what each message contains. */
  private final EventSource source;

  /** Where the orders go. */
  private final ExclusivePublication orders;

  /** The current message, reused for all of them. */
  private final OrderEvent event = new OrderEvent();

  /** The reserved space for the current message, reused for all of them. */
  private final BufferClaim claim = new BufferClaim();

  /**
   * Creates a sender.
   *
   * @param source decides what each message contains
   * @param orders where the orders go
   */
  OrderSender(EventSource source, ExclusivePublication orders)
  {
    this.source = source;
    this.orders = orders;
  }

  @Override
  public void send(long sequence, long intendedTime)
  {
    event.sequence = sequence;
    event.intendedTime = intendedTime;
    source.next(event);
    AeronLink.claim(orders, OrderCodec.ORDER_SIZE, claim);
    OrderCodec.writeOrder(event, claim.buffer(), claim.offset());
    claim.commit();
  }
}
