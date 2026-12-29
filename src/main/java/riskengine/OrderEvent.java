package riskengine;

/**
 * One order event. Mutable and primitives only, so that a ring buffer slot can be
 * reused for every message: do not keep a reference to an event after handling it.
 */
public final class OrderEvent {

    /** A client wants to open an order. */
    public static final byte TYPE_NEW = 1;
    /** Some or all of an open order has traded. */
    public static final byte TYPE_FILL = 2;
    /** An open order is withdrawn. */
    public static final byte TYPE_CANCEL = 3;

    /** An order to buy, which raises the position when filled. */
    public static final byte SIDE_BUY = 1;
    /** An order to sell, which lowers the position when filled. */
    public static final byte SIDE_SELL = 2;

    /** The event has not been processed yet. */
    public static final byte RESULT_NONE = 0;
    /** The event was applied to the risk state. */
    public static final byte RESULT_ACCEPT = 1;
    /** A new order for more than the client's order quantity limit. */
    public static final byte RESULT_REJECT_ORDER_SIZE = 2;
    /** A new order that, if filled, would take the client past their position limit. */
    public static final byte RESULT_REJECT_POSITION = 3;
    /** A new order that would take the client past their exposure limit. */
    public static final byte RESULT_REJECT_EXPOSURE = 4;
    /** A fill or cancel for an order that is not open. */
    public static final byte RESULT_REJECT_UNKNOWN_ORDER = 5;
    /** A new order when the maximum number of orders is already open. */
    public static final byte RESULT_REJECT_TABLE_FULL = 6;
    /** A fill for more than the order's remaining quantity. */
    public static final byte RESULT_REJECT_OVERFILL = 7;
    /** A new order with the ID of an order that is still open. */
    public static final byte RESULT_REJECT_DUPLICATE_ORDER = 8;
    /** A new order or fill whose quantity is zero or negative. */
    public static final byte RESULT_REJECT_INVALID_QUANTITY = 9;
    /** A new order whose price is zero, negative or above {@link RiskLimits#ABSOLUTE_MAX_PRICE}. */
    public static final byte RESULT_REJECT_INVALID_PRICE = 10;
    /** The type is not new, fill or cancel. */
    public static final byte RESULT_REJECT_UNKNOWN_EVENT_TYPE = 11;

    /** Price units in one dollar: prices are fixed point, in 1/10,000 of a dollar. */
    public static final long PRICE_SCALE = 10_000;

    /** Position in the input stream. */
    public long sequence;
    /** When the event should have been sent, in nanoseconds. */
    public long intendedTime;
    /** What the event does: one of the {@code TYPE_} constants. */
    public byte type;
    /** Identifies the order. The only field a cancel needs, apart from the type. */
    public long orderId;
    /** The client, a small integer used as an array index. Used only on a new order. */
    public int clientId;
    /** The symbol, a small integer used as an array index. Used only on a new order. */
    public int symbolId;
    /** {@link #SIDE_BUY} or {@link #SIDE_SELL}. Used only on a new order. */
    public byte side;
    /** Shares ordered, or shares traded on a fill. */
    public long quantity;
    /**
     * The order's price, or the trade price on a fill, in units of 1/{@link #PRICE_SCALE} of a
     * dollar. Exposure always uses the order's price.
     */
    public long price;
    /** Output: one of the {@code RESULT_} constants, written by the risk handler. */
    public byte result;
}
