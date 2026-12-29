package riskengine;

/**
 * Limits per client, held in arrays indexed by client ID. A value equal to its limit
 * is allowed. A client whose limits were never set has limits of zero.
 */
public final class RiskLimits {

    // Absolute maximums, chosen so that no calculation can overflow a long. The largest
    // order is worth 10^7 * 10^11 = 10^18, so the largest exposure plus one more order
    // is 2 * 10^18. A long holds about 9.2 * 10^18.

    /** Highest order quantity limit a client can have: 10 million shares. */
    public static final long ABSOLUTE_MAX_ORDER_QUANTITY = 10_000_000L;
    /** Highest price of a new order: $10 million, in price units. */
    public static final long ABSOLUTE_MAX_PRICE = 10_000_000L * OrderEvent.PRICE_SCALE;
    /** Highest position limit a client can have: 1 trillion shares. */
    public static final long ABSOLUTE_MAX_POSITION = 1_000_000_000_000L;
    /** Highest exposure limit a client can have: $100 trillion, in price units. */
    public static final long ABSOLUTE_MAX_EXPOSURE = 100_000_000_000_000L * OrderEvent.PRICE_SCALE;

    /** Largest quantity of a single order, by client ID. */
    private final long[] maxOrderQuantity;
    /** Largest absolute position in any one symbol, by client ID. */
    private final long[] maxPosition;
    /** Largest total value of open orders, by client ID. */
    private final long[] maxExposure;

    /**
     * Creates limits of zero for every client.
     *
     * @param clientCount number of clients; client IDs run from 0 to {@code clientCount - 1}
     */
    public RiskLimits(int clientCount) {
        maxOrderQuantity = new long[clientCount];
        maxPosition = new long[clientCount];
        maxExposure = new long[clientCount];
    }

    /**
     * Sets all of a client's limits.
     *
     * @param clientId the client
     * @param maxOrderQuantity largest quantity of a single order
     * @param maxPosition largest absolute position in any one symbol, long or short
     * @param maxExposure largest total of quantity * price over the client's open orders, in
     *     price units
     * @throws IllegalArgumentException if a limit is negative or above its absolute maximum
     */
    public void set(int clientId, long maxOrderQuantity, long maxPosition, long maxExposure) {
        requireInRange("maxOrderQuantity", maxOrderQuantity, ABSOLUTE_MAX_ORDER_QUANTITY);
        requireInRange("maxPosition", maxPosition, ABSOLUTE_MAX_POSITION);
        requireInRange("maxExposure", maxExposure, ABSOLUTE_MAX_EXPOSURE);
        this.maxOrderQuantity[clientId] = maxOrderQuantity;
        this.maxPosition[clientId] = maxPosition;
        this.maxExposure[clientId] = maxExposure;
    }

    /**
     * Checks that a limit is neither negative nor above its absolute maximum.
     *
     * @param name the limit, for the error message
     * @param value the value to check
     * @param max the highest value allowed
     * @throws IllegalArgumentException if the value is out of range
     */
    private static void requireInRange(String name, long value, long max) {
        if (value < 0 || value > max) {
            throw new IllegalArgumentException(name + " must be from 0 to " + max + ", but was " + value);
        }
    }

    /**
     * Returns how many clients there are.
     *
     * @return the number of clients
     */
    public int clientCount() {
        return maxOrderQuantity.length;
    }

    /**
     * Returns a client's order quantity limit.
     *
     * @param clientId the client
     * @return the largest quantity of a single order
     */
    public long maxOrderQuantity(int clientId) {
        return maxOrderQuantity[clientId];
    }

    /**
     * Returns a client's position limit.
     *
     * @param clientId the client
     * @return the largest absolute position in any one symbol, long or short
     */
    public long maxPosition(int clientId) {
        return maxPosition[clientId];
    }

    /**
     * Returns a client's exposure limit.
     *
     * @param clientId the client
     * @return the largest total of quantity * price over open orders, in price units
     */
    public long maxExposure(int clientId) {
        return maxExposure[clientId];
    }
}
