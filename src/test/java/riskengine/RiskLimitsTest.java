package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static riskengine.RiskLimits.*;

import org.junit.jupiter.api.Test;

/** Tests that limits are stored, and that values which could lead to overflow are refused. */
class RiskLimitsTest {

    /** Limits for a single client. */
    private final RiskLimits limits = new RiskLimits(1);

    /** Each limit can be set to exactly its absolute maximum. */
    @Test
    void absoluteMaximumsAreAllowed() {
        limits.set(0, ABSOLUTE_MAX_ORDER_QUANTITY, ABSOLUTE_MAX_POSITION, ABSOLUTE_MAX_EXPOSURE);

        assertEquals(ABSOLUTE_MAX_ORDER_QUANTITY, limits.maxOrderQuantity(0));
        assertEquals(ABSOLUTE_MAX_POSITION, limits.maxPosition(0));
        assertEquals(ABSOLUTE_MAX_EXPOSURE, limits.maxExposure(0));
    }

    /** No limit can be set above its absolute maximum. */
    @Test
    void limitsAboveTheAbsoluteMaximumAreRefused() {
        assertRefused(ABSOLUTE_MAX_ORDER_QUANTITY + 1, 0, 0);
        assertRefused(0, ABSOLUTE_MAX_POSITION + 1, 0);
        assertRefused(0, 0, ABSOLUTE_MAX_EXPOSURE + 1);
    }

    /** No limit can be negative. */
    @Test
    void negativeLimitsAreRefused() {
        assertRefused(-1, 0, 0);
        assertRefused(0, -1, 0);
        assertRefused(0, 0, -1);
    }

    /** The absolute maximums leave room for one more order at the highest exposure. */
    @Test
    void largestExposurePlusLargestOrderFitsInALong() {
        long largestOrder = Math.multiplyExact(ABSOLUTE_MAX_ORDER_QUANTITY, ABSOLUTE_MAX_PRICE);

        Math.addExact(ABSOLUTE_MAX_EXPOSURE, largestOrder); // throws on overflow
    }

    /** Checks that setting these limits throws an exception. */
    private void assertRefused(long maxOrderQuantity, long maxPosition, long maxExposure) {
        assertThrows(IllegalArgumentException.class,
                () -> limits.set(0, maxOrderQuantity, maxPosition, maxExposure));
    }
}
