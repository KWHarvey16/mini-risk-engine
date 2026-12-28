package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;
import static riskengine.OrderEvent.*;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** One test or more for every rule in the spec. The timeout catches endless probing in the order table. */
@Timeout(value = 5, threadMode = SEPARATE_THREAD)
class RiskHandlerTest {

    private static final int CLIENTS = 3;
    private static final int SYMBOLS = 4;
    private static final int MAX_OPEN_ORDERS = 4;

    /** $100.00 */
    private static final long PRICE = 100 * PRICE_SCALE;

    private static final long MAX_ORDER_QUANTITY = 1_000;
    private static final long MAX_POSITION = 1_500;
    private static final long MAX_EXPOSURE = 2_000 * PRICE;

    private RiskHandler handler;
    private long nextOrderId;

    @BeforeEach
    void setUp() {
        RiskLimits limits = new RiskLimits(CLIENTS);
        for (int client = 0; client < CLIENTS; client++) {
            limits.set(client, MAX_ORDER_QUANTITY, MAX_POSITION, MAX_EXPOSURE);
        }
        handler = new RiskHandler(limits, SYMBOLS, MAX_OPEN_ORDERS);
        nextOrderId = 1;
    }

    @Nested
    class NewOrder {

        @Test
        void withinLimitsIsAcceptedAndReservesExposure() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 100, PRICE));

            assertEquals(100 * PRICE, handler.exposure(0));
            assertEquals(0, handler.position(0, 0), "only a fill changes the position");
        }

        @Test
        void sellAlsoReservesPositiveExposure() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_SELL, 100, PRICE));

            assertEquals(100 * PRICE, handler.exposure(0));
        }

        @Test
        void exposureAddsUpAcrossSymbolsAndSides() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 100, PRICE));
            send(RESULT_ACCEPT, order(0, 1, SIDE_SELL, 200, PRICE));

            assertEquals(300 * PRICE, handler.exposure(0));
        }

        @Test
        void sizeAtLimitIsAccepted() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, MAX_ORDER_QUANTITY, PRICE));
        }

        @Test
        void sizeOverLimitIsRejected() {
            send(RESULT_REJECT_ORDER_SIZE, order(0, 0, SIDE_BUY, MAX_ORDER_QUANTITY + 1, PRICE));

            assertEquals(0, handler.exposure(0));
        }

        @Test
        void longPositionAtLimitIsAccepted() {
            openPosition(0, 0, SIDE_BUY, 1_000);

            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 500, PRICE));
        }

        @Test
        void longPositionOverLimitIsRejected() {
            openPosition(0, 0, SIDE_BUY, 1_000);

            send(RESULT_REJECT_POSITION, order(0, 0, SIDE_BUY, 501, PRICE));

            assertEquals(1_000, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

        @Test
        void shortPositionAtLimitIsAccepted() {
            openPosition(0, 0, SIDE_SELL, 1_000);

            send(RESULT_ACCEPT, order(0, 0, SIDE_SELL, 500, PRICE));
        }

        @Test
        void shortPositionOverLimitIsRejected() {
            openPosition(0, 0, SIDE_SELL, 1_000);

            send(RESULT_REJECT_POSITION, order(0, 0, SIDE_SELL, 501, PRICE));

            assertEquals(-1_000, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

        @Test
        void orderThatReducesAFullPositionIsAccepted() {
            openPosition(0, 0, SIDE_BUY, 1_000);
            openPosition(0, 0, SIDE_BUY, 500);

            send(RESULT_REJECT_POSITION, order(0, 0, SIDE_BUY, 1, PRICE));
            send(RESULT_ACCEPT, order(0, 0, SIDE_SELL, 1_000, PRICE));
        }

        @Test
        void exposureAtLimitIsAcceptedAndOverLimitIsRejected() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 1_000, PRICE));
            send(RESULT_ACCEPT, order(0, 1, SIDE_BUY, 1_000, PRICE));
            assertEquals(MAX_EXPOSURE, handler.exposure(0));

            send(RESULT_REJECT_EXPOSURE, order(0, 2, SIDE_BUY, 1, 1));

            assertEquals(MAX_EXPOSURE, handler.exposure(0));
        }

        @Test
        @DisplayName("checks run in spec order: size, then position, then exposure")
        void firstFailingCheckGivesTheRejectCode() {
            openPosition(0, 0, SIDE_BUY, 1_000);

            send(RESULT_REJECT_ORDER_SIZE, order(0, 0, SIDE_BUY, 1_001, 10 * PRICE));
            send(RESULT_REJECT_POSITION, order(0, 0, SIDE_BUY, 1_000, 10 * PRICE));
            send(RESULT_REJECT_EXPOSURE, order(0, 0, SIDE_BUY, 500, 10 * PRICE));
        }

        @Test
        void rejectedOrderIsNotOpen() {
            OrderEvent rejected = order(0, 0, SIDE_BUY, MAX_ORDER_QUANTITY + 1, PRICE);
            send(RESULT_REJECT_ORDER_SIZE, rejected);

            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(rejected));
        }

        @Test
        void eachClientHasItsOwnLimits() {
            RiskLimits limits = new RiskLimits(2);
            limits.set(0, 10, MAX_POSITION, MAX_EXPOSURE);
            limits.set(1, 20, MAX_POSITION, MAX_EXPOSURE);
            handler = new RiskHandler(limits, SYMBOLS, MAX_OPEN_ORDERS);

            send(RESULT_REJECT_ORDER_SIZE, order(0, 0, SIDE_BUY, 20, PRICE));
            send(RESULT_ACCEPT, order(1, 0, SIDE_BUY, 20, PRICE));
        }

        @Test
        void oneClientsExposureDoesNotCountAgainstAnother() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 1_000, PRICE));
            send(RESULT_ACCEPT, order(0, 1, SIDE_BUY, 1_000, PRICE));

            send(RESULT_ACCEPT, order(1, 0, SIDE_BUY, 1_000, PRICE));

            assertEquals(1_000 * PRICE, handler.exposure(1));
            assertEquals(0, handler.exposure(2));
        }
    }

    @Nested
    class Fill {

        @Test
        void fullFillMovesExposureToPosition() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, fill(order, 100, PRICE));

            assertEquals(100, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

        @Test
        void sellFillLowersPosition() {
            OrderEvent order = order(0, 0, SIDE_SELL, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, fill(order, 100, PRICE));

            assertEquals(-100, handler.position(0, 0));
            assertEquals(0, handler.exposure(0));
        }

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

        @Test
        void fillAtAnotherPriceReleasesWhatTheOrderReserved() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, fill(order, 40, PRICE - 5_000));
            assertEquals(60 * PRICE, handler.exposure(0));

            send(RESULT_ACCEPT, fill(order, 60, PRICE - 7_500));
            assertEquals(0, handler.exposure(0));
        }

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

        @Test
        void unknownOrderIsRejectedAndChangesNothing() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 100, PRICE));

            send(RESULT_REJECT_UNKNOWN_ORDER, fill(order(0, 0, SIDE_BUY, 100, PRICE), 100, PRICE));

            assertEquals(0, handler.position(0, 0));
            assertEquals(100 * PRICE, handler.exposure(0));
        }
    }

    @Nested
    class Cancel {

        @Test
        void releasesAllExposureOfAnUnfilledOrder() {
            OrderEvent order = order(0, 0, SIDE_BUY, 100, PRICE);
            send(RESULT_ACCEPT, order);

            send(RESULT_ACCEPT, cancel(order));

            assertEquals(0, handler.exposure(0));
            assertEquals(0, handler.position(0, 0));
        }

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

        @Test
        void unknownOrderIsRejectedAndChangesNothing() {
            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 100, PRICE));

            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(order(0, 0, SIDE_BUY, 100, PRICE)));

            assertEquals(100 * PRICE, handler.exposure(0));
        }
    }

    @Nested
    class FullOrderTable {

        private final OrderEvent[] open = new OrderEvent[MAX_OPEN_ORDERS];

        @BeforeEach
        void fillTable() {
            for (int i = 0; i < MAX_OPEN_ORDERS; i++) {
                open[i] = order(0, 0, SIDE_BUY, 10, PRICE);
                send(RESULT_ACCEPT, open[i]);
            }
        }

        @Test
        void newOrderIsRejectedAndReservesNothing() {
            send(RESULT_REJECT_TABLE_FULL, order(0, 0, SIDE_BUY, 10, PRICE));

            assertEquals(MAX_OPEN_ORDERS * 10 * PRICE, handler.exposure(0));
        }

        @Test
        void unknownOrderIsStillRejected() {
            OrderEvent neverSent = order(0, 0, SIDE_BUY, 10, PRICE);

            send(RESULT_REJECT_UNKNOWN_ORDER, cancel(neverSent));
            send(RESULT_REJECT_UNKNOWN_ORDER, fill(neverSent, 10, PRICE));
        }

        @Test
        void cancelMakesRoomForOneOrder() {
            send(RESULT_ACCEPT, cancel(open[1]));

            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 10, PRICE));
            send(RESULT_REJECT_TABLE_FULL, order(0, 0, SIDE_BUY, 10, PRICE));
        }

        @Test
        void fullFillMakesRoomForOneOrder() {
            send(RESULT_ACCEPT, fill(open[1], 10, PRICE));

            send(RESULT_ACCEPT, order(0, 0, SIDE_BUY, 10, PRICE));
            send(RESULT_REJECT_TABLE_FULL, order(0, 0, SIDE_BUY, 10, PRICE));
        }

        @Test
        void partialFillDoesNotMakeRoom() {
            send(RESULT_ACCEPT, fill(open[1], 9, PRICE));

            send(RESULT_REJECT_TABLE_FULL, order(0, 0, SIDE_BUY, 10, PRICE));
        }

        @Test
        void everyOpenOrderCanStillBeCancelled() {
            for (OrderEvent order : open) {
                send(RESULT_ACCEPT, cancel(order));
            }

            assertEquals(0, handler.exposure(0));
        }
    }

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

    private static OrderEvent fill(OrderEvent order, long quantity, long price) {
        OrderEvent event = followUp(TYPE_FILL, order);
        event.quantity = quantity;
        event.price = price;
        return event;
    }

    private static OrderEvent cancel(OrderEvent order) {
        return followUp(TYPE_CANCEL, order);
    }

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
