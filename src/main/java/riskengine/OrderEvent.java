package riskengine;

/**
 * One order event. Mutable and primitives only, so that a ring buffer slot can be
 * reused for every message: do not keep a reference to an event after handling it.
 */
public final class OrderEvent {

    public static final byte TYPE_NEW = 1;
    public static final byte TYPE_FILL = 2;
    public static final byte TYPE_CANCEL = 3;

    public static final byte SIDE_BUY = 1;
    public static final byte SIDE_SELL = 2;

    /** Not processed yet. */
    public static final byte RESULT_NONE = 0;
    public static final byte RESULT_ACCEPT = 1;
    public static final byte RESULT_REJECT_ORDER_SIZE = 2;
    public static final byte RESULT_REJECT_POSITION = 3;
    public static final byte RESULT_REJECT_EXPOSURE = 4;
    public static final byte RESULT_REJECT_UNKNOWN_ORDER = 5;
    public static final byte RESULT_REJECT_TABLE_FULL = 6;

    /** Prices are fixed point, in units of 1/10,000 of a dollar. */
    public static final long PRICE_SCALE = 10_000;

    /** Position in the input stream. */
    public long sequence;
    /** When the event should have been sent, in nanoseconds. */
    public long intendedTime;
    public byte type;
    public long orderId;
    public int clientId;
    public int symbolId;
    public byte side;
    public long quantity;
    public long price;
    /** Output: accept, or a reject reason code. */
    public byte result;
}
