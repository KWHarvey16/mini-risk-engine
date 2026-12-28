package riskengine;

/** Checks each order event against its client's limits. Not implemented yet. */
public final class RiskHandler {

    /**
     * @param maxOpenOrders exactly how many orders can be open at once; one more is
     *                      rejected with {@link OrderEvent#RESULT_REJECT_TABLE_FULL}
     */
    public RiskHandler(RiskLimits limits, int symbolCount, int maxOpenOrders) {
    }

    /** Applies the event to the risk state and writes the outcome to {@code event.result}. */
    public void onEvent(OrderEvent event) {
        throw new UnsupportedOperationException("TODO");
    }

    /** Filled position in shares: positive when long, negative when short. */
    public long position(int clientId, int symbolId) {
        throw new UnsupportedOperationException("TODO");
    }

    /** Total quantity * price reserved by the client's open orders. */
    public long exposure(int clientId) {
        throw new UnsupportedOperationException("TODO");
    }
}
