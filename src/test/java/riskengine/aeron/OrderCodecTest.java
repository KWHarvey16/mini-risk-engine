package riskengine.aeron;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.agrona.concurrent.UnsafeBuffer;
import org.junit.jupiter.api.Test;
import riskengine.OrderEvent;

/** Tests the format of the messages between the two processes. */
class OrderCodecTest
{

  /** Where the messages start, to check that offsets are relative. */
  private static final int START = 8;

  /** Every input field of an order survives the trip, and the message fits its size exactly. */
  @Test
  void orderCanBeReadBack()
  {
    OrderEvent sent = event();
    UnsafeBuffer buffer = new UnsafeBuffer(new byte[START + OrderCodec.ORDER_SIZE]);
    OrderCodec.writeOrder(sent, buffer, START);

    OrderEvent received = new OrderEvent();
    OrderCodec.readOrder(buffer, START, received);

    assertEquals(sent.sequence, OrderCodec.sequence(buffer, START));
    assertEquals(sent.intendedTime, OrderCodec.intendedTime(buffer, START));
    assertEquals(sent.type, received.type);
    assertEquals(sent.orderId, received.orderId);
    assertEquals(sent.clientId, received.clientId);
    assertEquals(sent.symbolId, received.symbolId);
    assertEquals(sent.side, received.side);
    assertEquals(sent.quantity, received.quantity);
    assertEquals(sent.price, received.price);
    assertEquals(OrderEvent.RESULT_NONE, received.result);
  }

  /** Every field of a reply survives the trip, and the message fits its size exactly. */
  @Test
  void replyCanBeReadBack()
  {
    OrderEvent sent = event();
    UnsafeBuffer buffer = new UnsafeBuffer(new byte[START + OrderCodec.REPLY_SIZE]);
    OrderCodec.writeReply(sent, buffer, START);

    OrderEvent received = new OrderEvent();
    OrderCodec.readReply(buffer, START, received);

    assertEquals(sent.sequence, received.sequence);
    assertEquals(sent.intendedTime, received.intendedTime);
    assertEquals(sent.result, received.result);
  }

  /** Creates an event with a different value in every field. */
  private static OrderEvent event()
  {
    OrderEvent event = new OrderEvent();
    event.sequence = 0x0102_0304_0506_0708L;
    event.intendedTime = -2; // The clock can be negative.
    event.type = OrderEvent.TYPE_CANCEL;
    event.orderId = Long.MAX_VALUE;
    event.clientId = 0x1122_3344;
    event.symbolId = 0x5566_7788;
    event.side = OrderEvent.SIDE_SELL;
    event.quantity = 0x1112_1314_1516_1718L;
    event.price = 0x2122_2324_2526_2728L;
    event.result = OrderEvent.RESULT_REJECT_OVERFILL;
    return event;
  }
}
