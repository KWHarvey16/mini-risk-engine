package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;
import static riskengine.OrderEvent.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests every rule in the spec, and the rules decided since. The timeout catches endless
 * probing in the order table; it is off while debugging.
 */
@Timeout(value = 5, threadMode = SEPARATE_THREAD)
class RiskHandlerTest {

    /** Number of clients. */
    private static final int CLIENTS = 3;
    /** Number of symbols. */
    private static final int SYMBOLS = 4;
    /** Small enough to fill the order table by hand. */
    private static final int MAX_OPEN_ORDERS = 4;

    /** $100.00, the price of most orders. */
    private static final long PRICE = 100 * PRICE_SCALE;

    /** Every client's order quantity limit. */
    private static final long MAX_ORDER_QUANTITY = 1_000;
    /** Every client's position limit, which takes more than one order to reach. */
    private static final long MAX_POSITION = 1_500;
    /** Every client's exposure limit: two orders of the largest size at {@link #PRICE}. */
    private static final long MAX_EXPOSURE = 2_000 * PRICE;

    /** The handler being tested. */
    private RiskHandler handler;
    /** The ID for the next order, so that every order gets its own. */
    private long nextOrderId;

    /** Starts each test with an empty handler and the same limits for every client. */
    @BeforeEach
    void setUp() {
        RiskLimits limits = new RiskLimits(CLIENTS);
        for (int client = 0; client < CLIENTS; client++) {
            limits.set(client, MAX_ORDER_QUANTITY, MAX_POSITION, MAX_EXPOSURE);
        }
        handler = new RiskHandler(limits, SYMBOLS, MAX_OPEN_ORDERS);
        nextOrderId = 1;
    }

    /** Rules for new orders. */
    @Nested
    class NewOrder {

        /** An order within every limit is accepted and reserves its value. */
        @Test
        void withinLimitsIsAcceptedAndReservesExposure() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 100, PRICE));

            assertEquals(100 * PRICE, handler.exposure(0));
            assertEquals(0, handler.position(0, 0), "only a fill changes the position");
        }

        /** A sell reserves exposure just as a buy does. */
        @Test
        void sellAlsoReservesPositiveExposure() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_SELL, 100, PRICE));

            assertEquals(100 * PRICE, handler.exposure(0));
        }

        /** Exposure is the sum over all of a client's open orders. */
        @Test
        void exposureAddsUpAcrossSymbolsAndSides() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 100, PRICE));
            send(RESULT_ACCEPT, order(0, 1, SIDE_SELL, 200, PRICE));

            assertEquals(300 * PRICE, handler.exposure(0));
        }

        /** A quantity exactly at the limit is accepted. */
        @Test
        void sizeAtLimitIsAccepted() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, MAX_ORDER_QUANTITY, PRICE));
        }

        /** A quantity one above the limit is rejected. */
        @Test
        void sizeOverLimitIsRejected() {
            send(RESULT_REJECT_ORDER_SIZE, order(0, 0, SIDE_BUY, MAX_ORDER_QUANTITY + 1, PRICE));

            assertEquals(0, handler.exposure(0));
        }

        /** A buy that would bring the position exactly to the limit is accepted. */
        @Test
        void longPositionAtLimitIsAccepted() {
            openPosition(0, 0, SIDE_BUY, 1_000);

            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 500, PRICE));
        }

        /** A buy that would take the position one past the limit is rejected. */
        @Test
        void longPositionOverLimitIsRejected() {
            openPosition(0, 0, SIDE_BUY, 1_000);

            send(RESULT_REJECT_POSITION, order(0, 0, SIDE_BUY, 501, PRICE));

            assertEquals(1_000, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

        /** A sell that would bring a short position exactly to the limit is accepted. */
        @Test
        void shortPositionAtLimitIsAccepted() {
            openPosition(0, 0, SIDE_SELL, 1_000);

            send(RESULT_ACCEPT, order(0, 0, SIDE_SELL, 500, PRICE));
        }

        /** A sell that would take a short position one past the limit is rejected. */
        @Test
        void shortPositionOverLimitIsRejected() {
            openPosition(0, 0, SIDE_SELL, 1_000);

            send(RESULT_REJECT_POSITION, order(0, 0, SIDE_SELL, 501, PRICE));

            assertEquals(-1_000, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

        /** At the position limit, a buy is rejected but a sell is accepted. */
        @Test
        void orderThatReducesAFullPositionIsAccepted() {
            openPosition(0, 0, SIDE_BUY, 1_000);
            openPosition(0, 0, SIDE_BUY, 500);

            send(RESULT_REJECT_POSITION, order(0, 0, SIDE_BUY, 1, PRICE));
            send(RESULT_ACCEPT, order(0, 0, SIDE_SELL, 1_000, PRICE));
        }

        /** Exposure can reach the limit exactly, but not pass it. */
        @Test
        void exposureAtLimitIsAcceptedAndOverLimitIsRejected() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 1_000, PRICE));
            send(RESULT_ACCEPT, order(0, 1, SIDE_BUY, 1_000, PRICE));
            assertEquals(MAX_EXPOSURE, handler.exposure(0));

            send(RESULT_REJECT_EXPOSURE, order(0, 2, SIDE_BUY, 1, 1));

            assertEquals(MAX_EXPOSURE, handler.exposure(0));
        }

        /** When several limits fail, the first one checked sets the result code. */
        @Test
        @DisplayName("checks run in spec order: size, then position, then exposure")
        void firstFailingCheckGivesTheRejectCode() {
            openPosition(0, 0, SIDE_BUY, 1_000);

            send(RESULT_REJECT_ORDER_SIZE, order(0, 0, SIDE_BUY, 1_001, 10 * PRICE));
            send(RESULT_REJECT_POSITION, order(0, 0, SIDE_BUY, 1_000, 10 * PRICE));
            send(RESULT_REJECT_EXPOSURE, order(0, 0, SIDE_BUY, 500, 10 * PRICE));
        }

        /** A rejected order cannot be cancelled. */
        @Test
        void rejectedOrderIsNotOpen() {
            OrderEvent rejected = order(0, 0, SIDE_BUY, MAX_ORDER_QUANTITY + 1, PRICE);
            send(RESULT_REJECT_ORDER_SIZE, rejected);

            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(rejected));
        }

        /** A new order cannot reuse the ID of an open order, which carries on as before. */
        @Test
        void duplicateOfAnOpenOrderIsRejectedAndTheFirstOrderIsUnchanged() {
            OrderEvent first = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, first);

            OrderEvent duplicate = order(1, 1, SIDE_SELL, 50, PRICE);
            duplicate.orderId = first.orderId;
            send(RESULT_REJECT_DUPLICATE_ORDER, duplicate);

            assertEquals(100 * PRICE, handler.exposure(0));
            assertEquals(0, handler.exposure(1));
            send(RESULT_ACCEPT, fill(first, 100, PRICE));
            assertEquals(100, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

        /** A new order with a negative quantity is rejected and not opened. */
        @Test
        void negativeQuantityIsRejected() {
            OrderEvent order = order(0, 0, SIDE_BUY, -100, PRICE);
            send(RESULT_REJECT_INVALID_QUANTITY, order);

            assertEquals(0, handler.exposure(0));
            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(order));
        }

        /** A new order with a quantity of zero is rejected and not opened. */
        @Test
        void zeroQuantityIsRejected() {
            OrderEvent order = order(0, 0, SIDE_BUY, 0, PRICE);
            send(RESULT_REJECT_INVALID_QUANTITY, order);

            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(order));
        }

        /** A new order with a price of zero is rejected and not opened. */
        @Test
        void zeroPriceIsRejected() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, 0);
            send(RESULT_REJECT_INVALID_PRICE, order);

            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(order));
        }

        /** A new order with a negative price is rejected and not opened. */
        @Test
        void negativePriceIsRejected() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, -PRICE);
            send(RESULT_REJECT_INVALID_PRICE, order);

            assertEquals(0, handler.exposure(0));
            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(order));
        }

        /** A price one above the absolute maximum is rejected, whatever the limits. */
        @Test
        void priceAboveAbsoluteMaximumIsRejected() {
            useLargestLimits();

            send(RESULT_REJECT_INVALID_PRICE, order(0, 0, SIDE_BUY, 1, RiskLimits.ABSOLUTE_MAX_PRICE + 1));

            assertEquals(0, handler.exposure(0));
        }

        /** A price that makes quantity * price wrap around is rejected. */
        @Test
        void priceThatWouldOverflowTheOrderValueIsRejected() {
            // 2 * price is just past the largest long, so it wraps around to a negative value.
            send(RESULT_REJECT_INVALID_PRICE, order(0, 0, SIDE_BUY, 2, Long.MAX_VALUE / 2 + 1));

            assertEquals(0, handler.exposure(0));
        }

        /** The largest order and exposure allowed can be added without wrapping around. */
        @Test
        void largestOrderOnTopOfLargestExposureDoesNotOverflow() {
            useLargestLimits();
            long quantity = RiskLimits.ABSOLUTE_MAX_ORDER_QUANTITY;
            long price = RiskLimits.ABSOLUTE_MAX_PRICE;
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, quantity, price));
            assertEquals(RiskLimits.ABSOLUTE_MAX_EXPOSURE, handler.exposure(0));

            send(RESULT_REJECT_EXPOSURE, order(0, 1, SIDE_BUY, quantity, price));

            assertEquals(RiskLimits.ABSOLUTE_MAX_EXPOSURE, handler.exposure(0));
        }

        /** Replaces the handler with one where client 0 has the highest limits allowed. */
        private void useLargestLimits() {
            RiskLimits limits = new RiskLimits(CLIENTS);
            limits.set(0, RiskLimits.ABSOLUTE_MAX_ORDER_QUANTITY, RiskLimits.ABSOLUTE_MAX_POSITION,
                    RiskLimits.ABSOLUTE_MAX_EXPOSURE);
            handler = new RiskHandler(limits, SYMBOLS, MAX_OPEN_ORDERS);
        }

        /** The same order can be too large for one client but not for another. */
        @Test
        void eachClientHasItsOwnLimits() {
            RiskLimits limits = new RiskLimits(2);
            limits.set(0, 10, MAX_POSITION, MAX_EXPOSURE);
            limits.set(1, 20, MAX_POSITION, MAX_EXPOSURE);
            handler = new RiskHandler(limits, SYMBOLS, MAX_OPEN_ORDERS);

            send(RESULT_REJECT_ORDER_SIZE, order(0, 0, SIDE_BUY, 20, PRICE));
            send(RESULT_ACCEPT, order(1, 0, SIDE_BUY, 20, PRICE));
        }

        /** A client at their exposure limit does not affect other clients. */
        @Test
        void oneClientsExposureDoesNotCountAgainstAnother() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 1_000, PRICE));
            send(RESULT_ACCEPT, order(0, 1, SIDE_BUY, 1_000, PRICE));

            send(RESULT_ACCEPT, order(1, 0, SIDE_BUY, 1_000, PRICE));

            assertEquals(1_000 * PRICE, handler.exposure(1));
            assertEquals(0, handler.exposure(2));
        }
    }

    /** Rules for fills. */
    @Nested
    class Fill {

        /** A full fill turns all of the exposure into position. */
        @Test
        void fullFillMovesExposureToPosition() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, fill(order, 100, PRICE));

            assertEquals(100, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

        /** Filling a sell makes the position negative. */
        @Test
        void sellFillLowersPosition() {
            OrderEvent order = order(0, 0, SIDE_SELL, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, fill(order, 100, PRICE));

            assertEquals(-100, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

        /** Each partial fill moves only its own quantity. */
        @Test
        void partialFillsMoveOnlyTheFilledQuantity() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, fill(order, 30, PRICE));
            assertEquals(30, handler.position(0, 0));
            assertEquals(70 * PRICE, handler.exposure(0));

            send(RESULT_ACCEPT, fill(order, 70, PRICE));
            assertEquals(100, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

        /** Exposure is released at the order's price, not the trade price, so none is left over. */
        @Test
        void fillAtAnotherPriceReleasesWhatTheOrderReserved() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, fill(order, 40, PRICE - 5_000));
            assertEquals(60 * PRICE, handler.exposure(0));

            send(RESULT_ACCEPT, fill(order, 60, PRICE - 7_500));
            assertEquals(0, handler.exposure(0));
        }

        /** A fill leaves every other position alone. */
        @Test
        void changesOnlyItsOwnClientAndSymbol() {
            openPosition(1, 2, SIDE_BUY, 100);

            for (int client = 0; client < CLIENTS; client++) {
                for (int symbol = 0; symbol < SYMBOLS; symbol++) {
                    long expected = client == 1 && symbol == 2 ? 100 : 0;
                    assertEquals(expected, handler.position(client, symbol),
                            "client " + client + ", symbol " + symbol);
                }
            }
        }

        /** A completely filled order can be neither filled again nor cancelled. */
        @Test
        void fullyFilledOrderIsNoLongerOpen() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);
            send(RESULT_ACCEPT, fill(order, 100, PRICE));

            send(RESULT_REJECT_UNKNOWN_ORDER, fill(order, 1, PRICE));
            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(order));

            assertEquals(100, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

        /** A fill for an order that is not open is rejected. */
        @Test
        void unknownOrderIsRejectedAndChangesNothing() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 100, PRICE));

            send(RESULT_REJECT_UNKNOWN_ORDER, fill(order(0, 0, SIDE_BUY, 100, PRICE), 100, PRICE));

            assertEquals(0, handler.position(0, 0));
            assertEquals(100 * PRICE, handler.exposure(0));
        }

        /** Wrong details on the fill are ignored in favour of the order's own. */
        @Test
        void usesTheOrdersOwnClientSymbolAndSide() {
            send(RESULT_ACCEPT, order(1, 2, SIDE_SELL, 50, PRICE));
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, withWrongDetails(fill(order, 40, PRICE)));

            assertEquals(40, handler.position(0, 0));
            assertEquals(60 * PRICE, handler.exposure(0));
            assertEquals(0, handler.position(1, 2), "position named by the event");
            assertEquals(50 * PRICE, handler.exposure(1), "client named by the event");
        }

        /** A fill with a negative quantity is rejected, and the order stays open. */
        @Test
        void negativeQuantityIsRejectedAndChangesNothing() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_REJECT_INVALID_QUANTITY, fill(order, -10, PRICE));

            assertEquals(0, handler.position(0, 0));
            assertEquals(100 * PRICE, handler.exposure(0));
            send(RESULT_ACCEPT, fill(order, 100, PRICE));
        }

        /** A fill with a quantity of zero is rejected, and the order stays open. */
        @Test
        void zeroQuantityIsRejectedAndChangesNothing() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_REJECT_INVALID_QUANTITY, fill(order, 0, PRICE));

            assertEquals(0, handler.position(0, 0));
            assertEquals(100 * PRICE, handler.exposure(0));
            send(RESULT_ACCEPT, fill(order, 100, PRICE));
        }

        /** A fill for more than the order is rejected. */
        @Test
        void overfillIsRejectedAndChangesNothing() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_REJECT_OVERFILL, fill(order, 101, PRICE));

            assertEquals(0, handler.position(0, 0));
            assertEquals(100 * PRICE, handler.exposure(0));
        }

        /** After a partial fill, only the remaining quantity can be filled. */
        @Test
        void overfillIsMeasuredAgainstTheRemainingQuantity() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);
            send(RESULT_ACCEPT, fill(order, 30, PRICE));

            send(RESULT_REJECT_OVERFILL, fill(order, 71, PRICE));

            assertEquals(30, handler.position(0, 0));
            assertEquals(70 * PRICE, handler.exposure(0));
        }

        /** An order can still be filled after an overfill was rejected. */
        @Test
        void orderStaysOpenAfterAnOverfill() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);
            send(RESULT_REJECT_OVERFILL, fill(order, 101, PRICE));

            send(RESULT_ACCEPT, fill(order, 100, PRICE));

            assertEquals(100, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }
    }

    /** Rules for cancels. */
    @Nested
    class Cancel {

        /** Cancelling an order that never traded releases everything it reserved. */
        @Test
        void releasesAllExposureOfAnUnfilledOrder() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, cancel(order));

            assertEquals(0, handler.exposure(0));
            assertEquals(0, handler.position(0, 0));
        }

        /** Cancelling a partly filled order releases the rest and keeps the position. */
        @Test
        void afterPartialFillReleasesOnlyTheRemainder() {
            OrderEvent other = order(0, 1, SIDE_BUY, 50, PRICE);
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, other);
            send(RESULT_ACCEPT, order);
            send(RESULT_ACCEPT, fill(order, 30, PRICE));

            send(RESULT_ACCEPT, cancel(order));

            assertEquals(50 * PRICE, handler.exposure(0), "the other order stays reserved");
            assertEquals(30, handler.position(0, 0), "filled shares stay in the position");
        }

        /** A wrong client on the cancel is ignored in favour of the order's own. */
        @Test
        void usesTheOrdersOwnClient() {
            send(RESULT_ACCEPT, order(1, 2, SIDE_SELL, 50, PRICE));
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, withWrongDetails(cancel(order)));

            assertEquals(0, handler.exposure(0));
            assertEquals(50 * PRICE, handler.exposure(1), "client named by the event");
        }

        /** An order can be cancelled only once. */
        @Test
        void secondCancelIsRejectedAndReleasesNothing() {
            OrderEvent other = order(0, 1, SIDE_BUY, 50, PRICE);
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, other);
            send(RESULT_ACCEPT, order);
            send(RESULT_ACCEPT, cancel(order));

            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(order));

            assertEquals(50 * PRICE, handler.exposure(0));
        }

        /** A cancel for an order that is not open is rejected. */
        @Test
        void unknownOrderIsRejectedAndChangesNothing() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 100, PRICE));

            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(order(0, 0, SIDE_BUY, 100, PRICE)));

            assertEquals(100 * PRICE, handler.exposure(0));
        }
    }

    /** An event that is not a new order, fill or cancel is rejected. */
    @Test
    void unknownEventTypeIsRejectedAndChangesNothing() {
        OrderEvent open = order(0, 0, SIDE_BUY, 100, PRICE);
        send(RESULT_ACCEPT, open);

        for (byte type : new byte[] {0, 4, -1}) {
            OrderEvent event = order(0, 0, SIDE_BUY, 10, PRICE);
            event.orderId = open.orderId;
            event.type = type;
            send(RESULT_REJECT_UNKNOWN_EVENT_TYPE, event);
        }

        assertEquals(0, handler.position(0, 0));
        assertEquals(100 * PRICE, handler.exposure(0));
        send(RESULT_ACCEPT, cancel(open));
    }

    /** Rules for when the maximum number of orders is open. */
    @Nested
    class FullOrderTable {

        /** The orders that fill the table. */
        private final OrderEvent[] open = new OrderEvent[MAX_OPEN_ORDERS];

        /** Opens as many orders as the table can hold. */
        @BeforeEach
        void fillTable() {
            for (int i = 0; i < MAX_OPEN_ORDERS; i++) {
                open[i] = order(0, 0, SIDE_BUY, 10, PRICE);
                send(RESULT_ACCEPT, open[i]);
            }
        }

        /** One more order is rejected and reserves nothing. */
        @Test
        void newOrderIsRejectedAndReservesNothing() {
            send(RESULT_REJECT_TABLE_FULL, order(0, 0, SIDE_BUY, 10, PRICE));

            assertEquals(MAX_OPEN_ORDERS * 10 * PRICE, handler.exposure(0));
        }

        /** A full table takes priority over a failed limit check. */
        @Test
        void fullTableIsReportedBeforeAFailedLimitCheck() {
            send(RESULT_REJECT_TABLE_FULL, order(0, 0, SIDE_BUY, MAX_ORDER_QUANTITY + 1, PRICE));
        }

        /** Looking up an order that is not open still ends when the table is full. */
        @Test
        void unknownOrderIsStillRejected() {
            OrderEvent neverSent = order(0, 0, SIDE_BUY, 10, PRICE);

            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(neverSent));
            send(RESULT_REJECT_UNKNOWN_ORDER, fill(neverSent, 10, PRICE));
        }

        /** Rejecting an unknown order must not free a place in the table. */
        @Test
        void unknownOrderDoesNotMakeRoom() {
            OrderEvent neverSent = order(0, 0, SIDE_BUY, 10, PRICE);
            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(neverSent));
            send(RESULT_REJECT_UNKNOWN_ORDER, fill(neverSent, 10, PRICE));

            send(RESULT_REJECT_TABLE_FULL, order(0, 0, SIDE_BUY, 10, PRICE));
        }

        /** Cancelling one order frees exactly one place. */
        @Test
        void cancelMakesRoomForOneOrder() {
            send(RESULT_ACCEPT, cancel(open[1]));

            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 10, PRICE));
            send(RESULT_REJECT_TABLE_FULL, order(0, 0, SIDE_BUY, 10, PRICE));
        }

        /** Filling one order completely frees exactly one place. */
        @Test
        void fullFillMakesRoomForOneOrder() {
            send(RESULT_ACCEPT, fill(open[1], 10, PRICE));

            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 10, PRICE));
            send(RESULT_REJECT_TABLE_FULL, order(0, 0, SIDE_BUY, 10, PRICE));
        }

        /** A partly filled order keeps its place. */
        @Test
        void partialFillDoesNotMakeRoom() {
            send(RESULT_ACCEPT, fill(open[1], 9, PRICE));

            send(RESULT_REJECT_TABLE_FULL, order(0, 0, SIDE_BUY, 10, PRICE));
        }

        /** Every order in a full table can be found and cancelled. */
        @Test
        void everyOpenOrderCanStillBeCancelled() {
            for (OrderEvent order : open) {
                send(RESULT_ACCEPT, cancel(order));
            }

            assertEquals(0, handler.exposure(0));
        }
    }

    /** Sends the event to the handler and checks the result code. */
    private void send(byte expectedResult, OrderEvent event) {
        handler.onEvent(event);
        assertEquals(expectedResult, event.result, "result code");
    }

    /** Builds a position with one order that is filled completely. */
    private void openPosition(int clientId, int symbolId, byte side, long quantity) {
        OrderEvent order = order(clientId, symbolId, side, quantity, PRICE);
        send(RESULT_ACCEPT, order);
        send(RESULT_ACCEPT, fill(order, quantity, PRICE));
    }

    /** Creates a new order with the next order ID. */
    private OrderEvent order(int clientId, int symbolId, byte side, long quantity, long price) {
        OrderEvent event = new OrderEvent();
        event.type = TYPE_NEW;
        event.orderId = nextOrderId++;
        event.clientId = clientId;
        event.symbolId = symbolId;
        event.side = side;
        event.quantity = quantity;
        event.price = price;
        return event;
    }

    /** Creates a fill whose client, symbol and side match the order. */
    private static OrderEvent fill(OrderEvent order, long quantity, long price) {
        OrderEvent event = followUp(TYPE_FILL, order);
        event.quantity = quantity;
        event.price = price;
        return event;
    }

    /** Creates a cancel whose client, symbol and side match the order. */
    private static OrderEvent cancel(OrderEvent order) {
        return followUp(TYPE_CANCEL, order);
    }

    /**
     * Changes the event to client 1, symbol 2 and sell, like values left in a reused event.
     * Use it on events for a client 0 buy order.
     */
    private static OrderEvent withWrongDetails(OrderEvent event) {
        event.clientId = 1;
        event.symbolId = 2;
        event.side = SIDE_SELL;
        return event;
    }

    /** Creates an event of the given type with the ID, client, symbol and side of the order. */
    private static OrderEvent followUp(byte type, OrderEvent order) {
        OrderEvent event = new OrderEvent();
        event.type = type;
        event.orderId = order.orderId;
        event.clientId = order.clientId;
        event.symbolId = order.symbolId;
        event.side = order.side;
        return event;
    }
}
