package riskengine;

/**
 * Limits per client, held in arrays indexed by client ID. A value equal to its limit
 * is allowed. A client whose limits were never set has limits of zero.
 */
public final class RiskLimits {

    private final long[] maxOrderQuantity;
    private final long[] maxPosition;
    private final long[] maxExposure;

    public RiskLimits(int clientCount) {
        maxOrderQuantity = new long[clientCount];
        maxPosition = new long[clientCount];
        maxExposure = new long[clientCount];
    }

    /**
     * @param maxOrderQuantity largest quantity of a single order
     * @param maxPosition      largest absolute position in any one symbol, long or short
     * @param maxExposure      largest total of quantity * price over the client's open
     *                         orders, in price units (1/10,000 of a dollar)
     */
    public void set(int clientId, long maxOrderQuantity, long maxPosition, long maxExposure) {
        if (maxOrderQuantity < 0 || maxPosition < 0 || maxExposure < 0) {
            throw new IllegalArgumentException("limits must not be negative");
        }
        this.maxOrderQuantity[clientId] = maxOrderQuantity;
        this.maxPosition[clientId] = maxPosition;
        this.maxExposure[clientId] = maxExposure;
    }

    public int clientCount() {
        return maxOrderQuantity.length;
    }

    public long maxOrderQuantity(int clientId) {
        return maxOrderQuantity[clientId];
    }

    public long maxPosition(int clientId) {
        return maxPosition[clientId];
    }

    public long maxExposure(int clientId) {
        return maxExposure[clientId];
    }
}
