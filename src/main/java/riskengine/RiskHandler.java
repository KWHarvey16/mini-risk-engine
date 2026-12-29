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

import java.util.HashMap;
import java.util.Map;

/**
 * Accepts or rejects each order event against its client's limits, and keeps the positions,
 * exposure and open orders that the checks depend on. It uses no locks, so only one thread may
 * use it, and it reads no clock or random numbers, so the same events always give the same
 * state.
 */
public final class RiskHandler {

    /** The limits that new orders are checked against. */
    private final RiskLimits limits;
    /** Total value reserved by open orders, by client ID. */
    private final long[] clientExposure;
    /** Filled position in shares, by client ID and then symbol ID. */
    private final long[][] clientPositions;
    /** Open orders by order ID. */
    private final Map<Long, OpenOrder> openOrderMap;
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
        clientPositions = new long[limits.clientCount()][symbolCount];
        openOrderMap = new HashMap<>();
    }

    /**
     * Applies the event to the risk state and writes the outcome to {@code event.result}. A
     * rejected event changes nothing else. The event can be reused as soon as this returns.
     *
     * @param event the event to process
     */
    public void onEvent(OrderEvent event)
    {
        if (event.type == TYPE_NEW) {
            long curExposure = clientExposure[event.clientId];
            long curPosition = clientPositions[event.clientId][event.symbolId];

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
            if (openOrderMap.containsKey(event.orderId)) {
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
            long potentialPosition = event.side == SIDE_BUY ? curPosition + event.quantity : curPosition - event.quantity;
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

            openOrderMap.put(event.orderId, openOrder(event));
            openOrderCount++;
        }
        else if (event.type == TYPE_CANCEL) {
            OpenOrder openOrder = openOrderMap.remove(event.orderId);
            if (openOrder == null) {
                event.result = RESULT_REJECT_UNKNOWN_ORDER;
                return;
            }
            openOrderCount--;

            // Deduct the remaining value of the open order.
            long remainingValue = openOrder.remainingQuantity * openOrder.price;
            clientExposure[openOrder.clientId] -= remainingValue;
        }
        else if (event.type == TYPE_FILL) {
            OpenOrder openOrder = openOrderMap.get(event.orderId);
            if (openOrder == null) {
                event.result = RESULT_REJECT_UNKNOWN_ORDER;
                return;
            }

            long fillQuantity = event.quantity;
            if (fillQuantity <= 0) {
                event.result = RESULT_REJECT_INVALID_QUANTITY;
                return;
            }
            if (fillQuantity > openOrder.remainingQuantity) {
                event.result = RESULT_REJECT_OVERFILL;
                return;
            }

            boolean isPartialFill = fillQuantity < openOrder.remainingQuantity;
            if (isPartialFill) {
                openOrder.remainingQuantity -= fillQuantity;
            }
            else {
                openOrderMap.remove(event.orderId);
                openOrderCount--;
            }

            long curExposure = clientExposure[openOrder.clientId];
            long curPosition = clientPositions[openOrder.clientId][openOrder.symbolId];

            long newPosition = 0;
            if(openOrder.side == SIDE_BUY) {
                newPosition = curPosition + fillQuantity;
            }
            else {
                newPosition = curPosition - fillQuantity;
            }
            long newExposure = curExposure - (fillQuantity * openOrder.price);

            clientPositions[openOrder.clientId][openOrder.symbolId] = newPosition;
            clientExposure[openOrder.clientId] = newExposure;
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
        return clientPositions[clientId][symbolId];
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
     * Copies what must be remembered about an accepted order, because the event will be
     * reused.
     *
     * @param event the new order
     * @return the open order, with its whole quantity remaining
     */
    protected OpenOrder openOrder(OrderEvent event)
    {
        OpenOrder openOrder = new OpenOrder();
        openOrder.orderId = event.orderId;
        openOrder.clientId = event.clientId;
        openOrder.symbolId = event.symbolId;
        openOrder.side = event.side;
        openOrder.remainingQuantity = event.quantity;
        openOrder.price = event.price;

        return openOrder;
    }

    /** An accepted order that has not been completely filled or cancelled. */
    public static class OpenOrder
    {
        /** Identifies the order. */
        public long orderId;
        /** The client whose exposure the order reserves. */
        public int clientId;
        /** The symbol being bought or sold. */
        public int symbolId;
        /** {@link OrderEvent#SIDE_BUY} or {@link OrderEvent#SIDE_SELL}. */
        public byte side;
        /** Shares not filled yet. */
        public long remainingQuantity;
        /** The order's own price, at which its exposure was reserved and is released. */
        public long price;
    }
}
