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
 * The milestone 1 invariants: exposure is never negative, and cancelling everything
 * returns it to zero. Seeds are fixed, so a failure can be repeated.
 */
@Timeout(value = 60, threadMode = SEPARATE_THREAD)
class RandomStreamTest {

    private static final int CLIENTS = 4;
    private static final int SYMBOLS = 8;
    private static final int MAX_OPEN_ORDERS = 64;
    private static final int EVENTS = 200_000;

    // Tight enough that the stream should run into every limit, and a full order table.
    private static final long MAX_ORDER_QUANTITY = 1_000;
    private static final long MAX_POSITION = 5_000;
    private static final long MAX_EXPOSURE = 10_000 * 100 * PRICE_SCALE;

    /** What the generator must remember to send valid fills and cancels. */
    private static final class OpenOrder {
        long id;
        int clientId;
        int symbolId;
        byte side;
        long price;
        long remaining;
    }

    /** One event for the whole stream, like a reused ring buffer slot. */
    private final OrderEvent event = new OrderEvent();
    private final List<OpenOrder> open = new ArrayList<>();
    private final int[] resultCounts = new int[RESULT_REJECT_TABLE_FULL + 1];

    private Random random;
    private RiskHandler handler;
    private long sequence;
    private long lastOrderId;
    private long lastClosedOrderId;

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
            } else if (choice < 85) {
                sendFill();
            } else {
                sendCancel(random.nextInt(open.size()));
            }
        }

        for (byte result = RESULT_ACCEPT; result <= RESULT_REJECT_TABLE_FULL; result++) {
            assertTrue(resultCounts[result] > 0, "stream never produced result code " + result);
        }

        while (!open.isEmpty()) {
            sendCancel(open.size() - 1);
        }
        for (int client = 0; client < CLIENTS; client++) {
            assertEquals(0, handler.exposure(client), "client " + client + " after cancelling everything");
        }
    }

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
        assertTrue(event.result != RESULT_NONE && event.result != RESULT_REJECT_UNKNOWN_ORDER,
                "unexpected result code " + event.result + " for a new order" + at());
        if (event.result == RESULT_ACCEPT) {
            open.add(order);
        }
    }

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

    private void close(int index) {
        lastClosedOrderId = open.get(index).id;
        OpenOrder last = open.removeLast();
        if (index < open.size()) {
            open.set(index, last);
        }
    }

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

    private String at() {
        return " at sequence " + sequence;
    }
}
