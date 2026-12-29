package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;
import static riskengine.OrderEvent.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Checks the milestone 1 invariants on random events: exposure is never negative, and
 * cancelling everything returns it to zero. Also checks each result code and the number of
 * open orders. Seeds are fixed, so a failure can be repeated.
 */
@Timeout(value = 60, threadMode = SEPARATE_THREAD)
class RandomStreamTest {

    /** Number of clients. */
    private static final int CLIENTS = 4;
    /** Number of symbols. */
    private static final int SYMBOLS = 8;
    /** Low enough that the stream should fill the order table. */
    private static final int MAX_OPEN_ORDERS = 64;
    /** Events sent for each seed, before everything is cancelled. */
    private static final int EVENTS = 200_000;

    // Tight enough that the stream should run into every limit, and a full order table.
    /** Every client's order quantity limit. */
    private static final long MAX_ORDER_QUANTITY = 1_000;
    /** Every client's position limit. */
    private static final long MAX_POSITION = 5_000;
    /** Every client's exposure limit: $1 million. */
    private static final long MAX_EXPOSURE = 10_000 * 100 * PRICE_SCALE;

    /** What the test must remember to send valid fills and cancels. */
    private static final class OpenOrder {
        /** The order ID. */
        long id;
        /** The client that sent the order. */
        int clientId;
        /** The symbol being bought or sold. */
        int symbolId;
        /** Buy or sell. */
        byte side;
        /** The order's own price. */
        long price;
        /** Shares not filled yet. */
        long remaining;
    }

    /** One event for the whole stream, like a reused ring buffer slot. */
    private final OrderEvent event = new OrderEvent();
    /** The orders that should be open in the handler. */
    private final List<OpenOrder> open = new ArrayList<>();
    /** How often each result code was seen, indexed by the code. */
    private final int[] resultCounts = new int[RESULT_REJECT_INVALID_PRICE + 1];

    /** The source of every random choice, created from the seed. */
    private Random random;
    /** The handler being tested. */
    private RiskHandler handler;
    /** Number of events sent so far. */
    private long sequence;
    /** The highest order ID used so far. */
    private long lastOrderId;
    /** The order that was filled completely or cancelled last, or 0 if there is none. */
    private long lastClosedOrderId;

    /** Sends a random stream, checks that it was varied enough, then cancels everything. */
    @ParameterizedTest(name = "seed {0}")
    @ValueSource(longs = {1, 2, 3, 4, 5})
    void exposureIsNeverNegativeAndReturnsToZero(long seed) {
        random = new Random(seed);
        RiskLimits limits = new RiskLimits(CLIENTS);
        for (int client = 0; client < CLIENTS; client++) {
            limits.set(client, MAX_ORDER_QUANTITY, MAX_POSITION, MAX_EXPOSURE);
        }
        handler = new RiskHandler(limits, SYMBOLS, MAX_OPEN_ORDERS);

        for (int i = 0; i < EVENTS; i++) {
            int choice = random.nextInt(100);
            if (choice < 10) {
                sendUnknownOrder();
            } else if (choice < 60 || open.isEmpty()) {
                sendNewOrder();
            } else if (choice < 63) {
                sendOverfill();
            } else if (choice < 65) {
                sendDuplicateOrder();
            } else if (choice < 67) {
                sendInvalidValue();
            } else if (choice < 85) {
                sendFill();
            } else {
                sendCancel(random.nextInt(open.size()));
            }
        }

        for (byte result = RESULT_ACCEPT; result <= RESULT_REJECT_INVALID_PRICE; result++) {
            assertTrue(resultCounts[result] > 0, "stream never produced result code " + result);
        }

        while (!open.isEmpty()) {
            sendCancel(open.size() - 1);
        }
        for (int client = 0; client < CLIENTS; client++) {
            assertEquals(0, handler.exposure(client), "client " + client + " after cancelling everything");
        }
    }

    /** Sends a new order with valid values, which may still break a limit. */
    private void sendNewOrder() {
        OpenOrder order = new OpenOrder();
        // Strides of 64 make IDs that share low bits, so they are likely to collide in a hash table.
        lastOrderId += random.nextBoolean() ? 1 : 64;
        order.id = lastOrderId;
        order.clientId = random.nextInt(CLIENTS);
        order.symbolId = random.nextInt(SYMBOLS);
        order.side = random.nextBoolean() ? SIDE_BUY : SIDE_SELL;
        order.price = random.nextLong(1, 200 * PRICE_SCALE + 1);
        order.remaining = random.nextLong(1, MAX_ORDER_QUANTITY + 101);

        send(TYPE_NEW, order, order.remaining, order.price);
        boolean expected = switch (event.result) {
            case RESULT_ACCEPT, RESULT_REJECT_ORDER_SIZE, RESULT_REJECT_POSITION,
                    RESULT_REJECT_EXPOSURE, RESULT_REJECT_TABLE_FULL -> true;
            default -> false;
        };
        assertTrue(expected,
                "unexpected result code " + event.result + " for a new order" + at());
        if (event.result == RESULT_ACCEPT) {
            open.add(order);
            assertTrue(open.size() <= MAX_OPEN_ORDERS, "more than " + MAX_OPEN_ORDERS + " open orders" + at());
        }
    }

    /** Fills all or part of a random open order. */
    private void sendFill() {
        int index = random.nextInt(open.size());
        OpenOrder order = open.get(index);
        long quantity = random.nextBoolean() ? order.remaining : random.nextLong(1, order.remaining + 1);
        // Fill at or below the order's price: exposure must still be released at the order's price.
        long price = random.nextLong(1, order.price + 1);

        send(TYPE_FILL, order, quantity, price);
        assertEquals(RESULT_ACCEPT, event.result, "fill of an open order" + at());
        order.remaining -= quantity;
        if (order.remaining == 0) {
            close(index);
        }
    }

    /** Sends too large a fill for a random open order, which stays open and unchanged. */
    private void sendOverfill() {
        OpenOrder order = open.get(random.nextInt(open.size()));
        long quantity = order.remaining + random.nextLong(1, 101);

        send(TYPE_FILL, order, quantity, order.price);
        assertEquals(RESULT_REJECT_OVERFILL, event.result, "overfill of an open order" + at());
    }

    /**
     * Sends a new order with an open order's ID. If other checks fail too, any reject code
     * will do.
     */
    private void sendDuplicateOrder() {
        OpenOrder order = open.get(random.nextInt(open.size()));
        send(TYPE_NEW, order, 1, 1);
        assertRejected("duplicate of an open order");
    }

    /**
     * Sends a fill or new order whose quantity is zero or negative, or a new order whose price
     * is out of range.
     */
    private void sendInvalidValue() {
        OpenOrder order = open.get(random.nextInt(open.size()));
        long invalidValue = -random.nextLong(0, 11);
        if (random.nextBoolean()) {
            send(TYPE_FILL, order, invalidValue, order.price);
            assertEquals(RESULT_REJECT_INVALID_QUANTITY, event.result, "fill of " + invalidValue + at());
            return;
        }
        OpenOrder invalid = new OpenOrder();
        invalid.id = ++lastOrderId;
        invalid.clientId = order.clientId;
        invalid.symbolId = order.symbolId;
        invalid.side = order.side;
        boolean invalidQuantity = random.nextBoolean();
        if (!invalidQuantity && random.nextBoolean()) {
            invalidValue = random.nextLong(RiskLimits.ABSOLUTE_MAX_PRICE + 1, Long.MAX_VALUE);
        }
        send(TYPE_NEW, invalid, invalidQuantity ? invalidValue : 10, invalidQuantity ? PRICE_SCALE : invalidValue);
        assertRejected("new order with an invalid " + (invalidQuantity ? "quantity" : "price"));
    }

    /** Checks that the last event was rejected, with any reject code. */
    private void assertRejected(String what) {
        assertTrue(event.result != RESULT_NONE && event.result != RESULT_ACCEPT,
                what + " gave result code " + event.result + at());
    }

    /** Cancels the open order at the given index. */
    private void sendCancel(int index) {
        send(TYPE_CANCEL, open.get(index), 0, 0);
        assertEquals(RESULT_ACCEPT, event.result, "cancel of an open order" + at());
        close(index);
    }

    /** Fills or cancels an order that was never sent, or one that is already closed. */
    private void sendUnknownOrder() {
        OpenOrder order = new OpenOrder();
        boolean useClosed = lastClosedOrderId != 0 && random.nextBoolean();
        order.id = useClosed ? lastClosedOrderId : lastOrderId + 1_000_000;
        order.clientId = random.nextInt(CLIENTS);
        order.symbolId = random.nextInt(SYMBOLS);
        order.side = SIDE_BUY;

        if (random.nextBoolean()) {
            send(TYPE_FILL, order, 10, PRICE_SCALE);
        } else {
            send(TYPE_CANCEL, order, 0, 0);
        }
        assertEquals(RESULT_REJECT_UNKNOWN_ORDER, event.result, "order that is not open" + at());
    }

    /** Forgets the open order at the given index, once it is filled completely or cancelled. */
    private void close(int index) {
        lastClosedOrderId = open.get(index).id;
        OpenOrder last = open.removeLast();
        if (index < open.size()) {
            open.set(index, last);
        }
    }

    /** Sends one event, counts its result and checks that no exposure is negative. */
    private void send(byte type, OpenOrder order, long quantity, long price) {
        event.sequence = ++sequence;
        event.type = type;
        event.orderId = order.id;
        event.clientId = order.clientId;
        event.symbolId = order.symbolId;
        event.side = order.side;
        event.quantity = quantity;
        event.price = price;
        event.result = RESULT_NONE;

        handler.onEvent(event);

        resultCounts[event.result]++;
        for (int client = 0; client < CLIENTS; client++) {
            long exposure = handler.exposure(client);
            assertTrue(exposure >= 0, "client " + client + " has negative exposure " + exposure + at());
        }
    }

    /** Says where in the stream a check failed. */
    private String at() {
        return " at sequence " + sequence;
    }
}
