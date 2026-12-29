package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Tests that the simulated orders are repeatable and give the risk handler realistic work. */
class OrderFlowTest
{

  /** Enough events to reach the steady state and reuse every array entry. */
  private static final int EVENTS = 200_000;

  /** Two flows with the same seed give the same events. */
  @Test
  void sameSeedGivesTheSameEvents()
  {
    OrderFlow first = new OrderFlow(7);
    OrderFlow second = new OrderFlow(7);
    OrderEvent a = new OrderEvent();
    OrderEvent b = new OrderEvent();

    for (int i = 0; i < EVENTS; i++) {
      first.next(a);
      second.next(b);
      assertEquals(a.type, b.type);
      assertEquals(a.orderId, b.orderId);
      assertEquals(a.clientId, b.clientId);
      assertEquals(a.symbolId, b.symbolId);
      assertEquals(a.side, b.side);
      assertEquals(a.quantity, b.quantity);
      assertEquals(a.price, b.price);
    }
  }

  /** The handler accepts everything except the oversized orders, and sees every event type. */
  @Test
  void onlyOversizedOrdersAreRejected()
  {
    OrderFlow flow = new OrderFlow(1);
    RiskHandler handler = new RiskHandler(OrderFlow.limits(), OrderFlow.SYMBOLS,
        OrderFlow.MAX_OPEN_ORDERS);
    OrderEvent event = new OrderEvent();
    int[] typeCounts = new int[4];
    int rejected = 0;

    for (int i = 0; i < EVENTS; i++) {
      flow.next(event);
      handler.onEvent(event);
      typeCounts[event.type]++;
      if (event.quantity > OrderFlow.MAX_ORDER_QUANTITY) {
        assertEquals(OrderEvent.RESULT_REJECT_ORDER_SIZE, event.result);
        rejected++;
      }
      else {
        assertEquals(OrderEvent.RESULT_ACCEPT, event.result, "event " + i);
      }
    }

    assertTrue(rejected > 0);
    for (byte type : new byte[] { OrderEvent.TYPE_NEW, OrderEvent.TYPE_FILL,
        OrderEvent.TYPE_CANCEL }) {
      assertTrue(typeCounts[type] > EVENTS / 10, "too few events of type " + type);
    }
  }
}
