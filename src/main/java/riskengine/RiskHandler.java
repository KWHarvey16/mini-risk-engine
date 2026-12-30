package riskengine;

import static riskengine.OrderEvent.RESULT_ACCEPT;
import static riskengine.OrderEvent.RESULT_REJECT_DUPLICATE_ORDER;
import static riskengine.OrderEvent.RESULT_REJECT_EXPOSURE;
import static riskengine.OrderEvent.RESULT_REJECT_INVALID_PRICE;
import static riskengine.OrderEvent.RESULT_REJECT_INVALID_QUANTITY;
import static riskengine.OrderEvent.RESULT_REJECT_ORDER_SIZE;
import static riskengine.OrderEvent.RESULT_REJECT_OVERFILL;
import static riskengine.OrderEvent.RESULT_REJECT_POSITION;
import static riskengine.OrderEvent.RESULT_REJECT_TABLE_FULL;
import static riskengine.OrderEvent.RESULT_REJECT_UNKNOWN_EVENT_TYPE;
import static riskengine.OrderEvent.RESULT_REJECT_UNKNOWN_ORDER;
import static riskengine.OrderEvent.SIDE_BUY;
import static riskengine.OrderEvent.TYPE_CANCEL;
import static riskengine.OrderEvent.TYPE_FILL;
import static riskengine.OrderEvent.TYPE_NEW;

import riskengine.OrderTable.Order;

/**
 * Accepts or rejects each order event against its client's limits, and keeps the positions,
 * exposure and open orders that the checks depend on. It uses no locks, so only one thread may
 * use it, and it reads no clock or random numbers, so the same events always give the same
 * state.
 */
public final class RiskHandler
{

  /** The limits that new orders are checked against. */
  private final RiskLimits limits;

  /** Total value reserved by open orders, by client ID. */
  private final long[] clientExposure;

  /** Filled position in shares, for every client and symbol. See {@link #positionIndex}. */
  private final long[] clientPositions;

  /** Number of symbols, which is also how many positions each client has. */
  private final int symbolCount;

  /** Open orders by order ID. */
  private final OrderTable orderTable;

  /** How many orders can be open at once, over all clients. */
  private final long maxOpenOrders;

  /** How many orders are open now. */
  private long openOrderCount = 0;

  /**
   * Creates a handler with no positions and no open orders.
   *
   * @param limits each client's limits
   * @param symbolCount number of symbols; symbol IDs run from 0 to {@code symbolCount - 1}
   * @param maxOpenOrders exactly how many orders can be open at once; one more is rejected
   *     with {@link OrderEvent#RESULT_REJECT_TABLE_FULL}
   */
  public RiskHandler(RiskLimits limits, int symbolCount, int maxOpenOrders)
  {
    this.limits = limits;
    this.maxOpenOrders = maxOpenOrders;
    clientExposure = new long[limits.clientCount()];
    this.symbolCount = symbolCount;
    clientPositions = new long[limits.clientCount() * symbolCount];
    orderTable = new OrderTable(maxOpenOrders);
  }

  /**
   * Applies the event to the risk state and writes the outcome to {@code event.result}. A
   * rejected event changes nothing else. The event can be reused as soon as this returns.
   *
   * <p>The sender must make sure that the client and symbol IDs of a new order are in range.
   * They are not checked here: a symbol ID that is too large can change another client's
   * position.
   *
   * @param event the event to process
   */
  public void onEvent(OrderEvent event)
  {
    if (event.type == TYPE_NEW) {
      long curExposure = clientExposure[event.clientId];
      long curPosition = clientPositions[positionIndex(event.clientId, event.symbolId)];

      // Reject orders where quantity is zero or negative.
      if (event.quantity <= 0) {
        event.result = RESULT_REJECT_INVALID_QUANTITY;
        return;
      }

      // Reject orders where price is zero, negative or above the absolute maximum.
      if (event.price <= 0 || event.price > RiskLimits.ABSOLUTE_MAX_PRICE) {
        event.result = RESULT_REJECT_INVALID_PRICE;
        return;
      }

      // Reject orders that reuse the ID of an open order.
      if (orderTable.hasOrder(event.orderId)) {
        event.result = RESULT_REJECT_DUPLICATE_ORDER;
        return;
      }

      // Reject orders when the maximum number of orders is already open.
      if (openOrderCount == maxOpenOrders) {
        event.result = RESULT_REJECT_TABLE_FULL;
        return;
      }

      // Reject orders where quantity exceeds the limit.
      long maxQuantity = limits.maxOrderQuantity(event.clientId);
      if (event.quantity > maxQuantity) {
        event.result = RESULT_REJECT_ORDER_SIZE;
        return;
      }

      // Reject order where position would exceed the limit if filled.
      long maxPosition = limits.maxPosition(event.clientId);
      long potentialPosition = event.side == SIDE_BUY ? curPosition + event.quantity
          : curPosition - event.quantity;
      if (potentialPosition > maxPosition || potentialPosition < -maxPosition) {
        event.result = RESULT_REJECT_POSITION;
        return;
      }

      long orderValue = event.quantity * event.price; // Positive regardless of side.
      long newExposure = curExposure + orderValue;
      long maxExposure = limits.maxExposure(event.clientId);
      if (newExposure > maxExposure) {
        event.result = RESULT_REJECT_EXPOSURE;
        return;
      }
      clientExposure[event.clientId] = newExposure;

      orderTable.putOrder(event);
      openOrderCount++;
    }
    else if (event.type == TYPE_CANCEL) {
      Order order = orderTable.getOrder(event.orderId);
      if (order == null) {
        event.result = RESULT_REJECT_UNKNOWN_ORDER;
        return;
      }
      int clientId = order.clientId;
      long remainingValue = order.remainingQuantity * order.price;

      if (!orderTable.deleteOrder(event.orderId)) {
        event.result = RESULT_REJECT_UNKNOWN_ORDER;
        return;
      }
      openOrderCount--;

      // Deduct the remaining value of the open order.
      clientExposure[clientId] -= remainingValue;
    }
    else if (event.type == TYPE_FILL) {
      Order order = orderTable.getOrder(event.orderId);
      if (order == null) {
        event.result = RESULT_REJECT_UNKNOWN_ORDER;
        return;
      }

      long fillQuantity = event.quantity;
      if (fillQuantity <= 0) {
        event.result = RESULT_REJECT_INVALID_QUANTITY;
        return;
      }
      if (fillQuantity > order.remainingQuantity) {
        event.result = RESULT_REJECT_OVERFILL;
        return;
      }

      boolean isPartialFill = fillQuantity < order.remainingQuantity;
      if (isPartialFill) {
        order.remainingQuantity -= fillQuantity;
      }

      long curExposure = clientExposure[order.clientId];
      int positionIndex = positionIndex(order.clientId, order.symbolId);
      long curPosition = clientPositions[positionIndex];

      long newPosition = 0;
      if (order.side == SIDE_BUY) {
        newPosition = curPosition + fillQuantity;
      }
      else {
        newPosition = curPosition - fillQuantity;
      }
      long newExposure = curExposure - (fillQuantity * order.price);

      clientPositions[positionIndex] = newPosition;
      clientExposure[order.clientId] = newExposure;

      if (!isPartialFill) {
        orderTable.deleteOrder(event.orderId);
        openOrderCount--;
      }
    }
    else {
      event.result = RESULT_REJECT_UNKNOWN_EVENT_TYPE;
      return;
    }

    event.result = RESULT_ACCEPT;
  }

  /**
   * Returns a client's filled position in one symbol. Open orders are not included.
   *
   * @param clientId the client
   * @param symbolId the symbol
   * @return the position in shares: positive when long, negative when short
   */
  public long position(int clientId, int symbolId)
  {
    return clientPositions[positionIndex(clientId, symbolId)];
  }

  /**
   * Returns the total value reserved by a client's open orders.
   *
   * @param clientId the client
   * @return the sum of remaining quantity * order price, in price units
   */
  public long exposure(int clientId)
  {
    return clientExposure[clientId];
  }

  /**
   * Returns where a position is stored. Each client's positions are next to each other, in order of
   * symbol ID.
   *
   * @param clientId the client
   * @param symbolId the symbol
   * @return the index in {@link #clientPositions}
   */
  private int positionIndex(int clientId, int symbolId)
  {
    return clientId * symbolCount + symbolId;
  }
}
