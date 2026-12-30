package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Tests the order table without the risk rules. Most tests use a table of 8 slots and choose order
 * IDs by their ideal slot, so that they still work if {@link OrderTable#getIdealSlot} changes. The
 * timeout catches endless searches.
 */
@Timeout(value = 30, threadMode = SEPARATE_THREAD)
class OrderTableTest
{

  /** Most orders in the small table. */
  private static final int MAX_OPEN_ORDERS = 4;
  /** Slots in the small table: twice {@link #MAX_OPEN_ORDERS}, already a power of two. */
  private static final int SLOTS = 8;
  /** Order IDs that are easy to handle wrongly. */
  private static final long[] UNUSUAL_IDS = { 0, -1, Long.MIN_VALUE, Long.MAX_VALUE };

  /** The table being tested. */
  private OrderTable table = new OrderTable(MAX_OPEN_ORDERS);

  /** The result is the smallest power of two that is large enough. */
  @ParameterizedTest
  @CsvSource({ "1, 1", "2, 2", "3, 4", "4, 4", "5, 8", "8, 8", "9, 16", "128, 128",
      "2047, 2048", "2048, 2048", "2049, 4096", "536870912, 536870912", "1073741824, 1073741824" })
  void powerOfTwoIsTheSmallestThatIsLargeEnough(int value, int expected)
  {
    assertEquals(expected, table.getPowerOfTwo(value));
  }

  /** The ideal slot is always inside the table, even for negative IDs. */
  @Test
  void idealSlotIsInsideTheTable()
  {
    for (long orderId = -100; orderId <= 100; orderId++) {
      assertIdealSlotInRange(orderId);
    }
    for (long orderId : UNUSUAL_IDS) {
      assertIdealSlotInRange(orderId);
    }
  }

  /** Sequential IDs, the most common kind, use every slot. */
  @Test
  void sequentialIdsUseEverySlot()
  {
    for (int slot = 0; slot < SLOTS; slot++) {
      idsWithIdealSlots(slot);
    }
  }

  /** Storing and finding orders. */
  @Nested
  class PutAndGet
  {

    /** An empty table finds nothing, including ID 0, which is what new arrays contain. */
    @Test
    void emptyTableFindsNothing()
    {
      for (long orderId : UNUSUAL_IDS) {
        assertNull(table.getOrder(orderId), "order " + orderId);
      }
    }

    /** Every field of the new order is saved. */
    @Test
    void savesEveryField()
    {
      OrderEvent event = event(42);

      table.putOrder(event);

      OrderTable.Order order = table.getOrder(42);
      assertNotNull(order);
      assertEquals(42, order.orderId);
      assertEquals(event.clientId, order.clientId);
      assertEquals(event.symbolId, order.symbolId);
      assertEquals(event.side, order.side);
      assertEquals(event.quantity, order.remainingQuantity);
      assertEquals(event.price, order.price);
    }

    /** The table copies the event, because the ring buffer reuses it. */
    @Test
    void doesNotDependOnTheEventAfterwards()
    {
      OrderEvent event = event(1);
      table.putOrder(event);

      event.orderId = 2;
      event.clientId++;
      event.symbolId++;
      event.side = OrderEvent.SIDE_BUY;
      event.quantity++;
      event.price++;

      assertHasOrder(1);
      assertNull(table.getOrder(2));
    }

    /** A partial fill changes the order in the table, not a copy of it. */
    @Test
    void keepsAChangeToTheRemainingQuantity()
    {
      put(1);

      table.getOrder(1).remainingQuantity = 5;

      assertEquals(5, table.getOrder(1).remainingQuantity);
    }

    /** Zero, negative and extreme IDs are ordinary IDs, and can be open together. */
    @Test
    void anyOrderIdCanBeUsed()
    {
      put(UNUSUAL_IDS);

      assertHasOrders(UNUSUAL_IDS);
    }

    /** Orders with the same ideal slot are all found, also when they wrap past the last slot. */
    @ParameterizedTest
    @ValueSource(ints = { 0, 3, 6, 7 })
    void findsOrdersWithTheSameIdealSlot(int slot)
    {
      long[] ids = idsWithIdealSlots(slot, slot, slot, slot, slot);
      put(ids[0], ids[1], ids[2], ids[3]);

      assertHasOrders(ids[0], ids[1], ids[2], ids[3]);
      assertNull(table.getOrder(ids[4]), "never added");
    }

    /** The table holds the promised number of orders, whether or not it is a power of two. */
    @ParameterizedTest
    @ValueSource(ints = { 1, 2, 3, 4, 5, 64, 100, 1_024 })
    void holdsTheMaximumNumberOfOrders(int maxOpenOrders)
    {
      table = new OrderTable(maxOpenOrders);
      for (long orderId = 1; orderId <= maxOpenOrders; orderId++) {
        put(orderId);
      }

      for (long orderId = 1; orderId <= maxOpenOrders; orderId++) {
        assertHasOrder(orderId);
      }
      assertNull(table.getOrder(0));
      assertNull(table.getOrder(maxOpenOrders + 1));
    }
  }

  /** Deleting orders, which must not hide the orders that stay. */
  @Nested
  class Delete
  {

    /** A deleted order is gone, and cannot be deleted again. */
    @Test
    void removesTheOrder()
    {
      for (long orderId : UNUSUAL_IDS) {
        put(orderId);

        assertTrue(table.deleteOrder(orderId), "first delete of " + orderId);

        assertNull(table.getOrder(orderId), "order " + orderId);
        assertFalse(table.deleteOrder(orderId), "second delete of " + orderId);
      }
    }

    /** Deleting an ID that is not in the table reports false and changes nothing. */
    @Test
    void unknownOrderChangesNothing()
    {
      long[] ids = idsWithIdealSlots(3, 3, 3, 3);
      assertFalse(table.deleteOrder(ids[3]), "empty table");
      put(ids[0], ids[1], ids[2]);

      assertFalse(table.deleteOrder(ids[3]));

      assertHasOrders(ids[0], ids[1], ids[2]);
    }

    /** An ID can be used again with new values, and nothing is left of the old order. */
    @Test
    void sameIdCanBeAddedAgain()
    {
      put(1);
      table.getOrder(1).remainingQuantity = 5;
      table.deleteOrder(1);

      put(1);

      assertHasOrder(1);
    }

    /** Three orders share an ideal slot. Whichever is deleted, the other two are still found. */
    @ParameterizedTest
    @ValueSource(ints = { 0, 1, 2 })
    void keepsOrdersWithTheSameIdealSlot(int deleted)
    {
      assertDeleteKeepsTheOthers(deleted, 3, 3, 3);
    }

    /** An order that is already in its ideal slot must not move in front of it. */
    @Test
    void doesNotMoveAnOrderBeforeItsIdealSlot()
    {
      assertDeleteKeepsTheOthers(0, 3, 4);
      assertDeleteKeepsTheOthers(0, 3, 3, 5);
    }

    /** The second order cannot fill the gap, but the third, further on, must. */
    @Test
    void looksPastAnOrderThatCannotMove()
    {
      assertDeleteKeepsTheOthers(0, 3, 4, 3);
    }

    /** Moving an order leaves a new gap, which must be closed too. */
    @Test
    void closesTheGapLeftByAMovedOrder()
    {
      assertDeleteKeepsTheOthers(0, 3, 3, 4, 5);
    }

    /** The same rules hold when the orders wrap from the last slot to the first. */
    @Test
    void closesAGapAcrossTheEndOfTheTable()
    {
      assertDeleteKeepsTheOthers(0, 7, 7, 7);
      assertDeleteKeepsTheOthers(1, 6, 6, 6, 6);
      assertDeleteKeepsTheOthers(0, 7, 0);
      assertDeleteKeepsTheOthers(0, 7, 0, 7);
      assertDeleteKeepsTheOthers(0, 7, 7, 0, 1);
    }

    /** Every way to place four orders in eight slots, deleting each order first in turn. */
    @Test
    void keepsTheOthersForEveryArrangement()
    {
      int arrangements = SLOTS * SLOTS * SLOTS * SLOTS;
      for (int i = 0; i < arrangements; i++) {
        for (int deleted = 0; deleted < 4; deleted++) {
          assertDeleteKeepsTheOthers(deleted, i % SLOTS, i / SLOTS % SLOTS,
              i / (SLOTS * SLOTS) % SLOTS, i / (SLOTS * SLOTS * SLOTS));
        }
      }
    }

    /** Deleted orders leave no trace, however many come and go. */
    @Test
    void placesCanBeReusedForever()
    {
      for (long orderId = 1; orderId <= 100_000; orderId++) {
        put(orderId);
        if (orderId > MAX_OPEN_ORDERS - 1) {
          assertTrue(table.deleteOrder(orderId - (MAX_OPEN_ORDERS - 1)));
        }
      }

      assertHasOrders(99_998, 99_999, 100_000);
      assertNull(table.getOrder(99_997));
    }
  }

  /** Random adds, changes and deletes give the same answers as a {@link HashMap}. */
  @ParameterizedTest(name = "seed {0}")
  @ValueSource(longs = { 1, 2, 3, 4, 5 })
  void behavesLikeAHashMap(long seed)
  {
    int maxOpenOrders = 64;
    table = new OrderTable(maxOpenOrders);
    Random random = new Random(seed);
    Map<Long, Long> expectedQuantities = new HashMap<>();
    List<Long> openIds = new ArrayList<>();

    for (int i = 0; i < 200_000; i++) {
      // Few enough IDs to be used many times. Multiples of 64 are likely to collide.
      long orderId = random.nextLong(-100, 100) * (random.nextBoolean() ? 1 : 64);
      boolean isOpen = expectedQuantities.containsKey(orderId);
      if (!isOpen && openIds.size() < maxOpenOrders && random.nextInt(100) < 70) {
        put(orderId);
        expectedQuantities.put(orderId, event(orderId).quantity);
        openIds.add(orderId);
      }
      else if (isOpen && random.nextBoolean()) {
        long quantity = random.nextLong(1, 1_000);
        table.getOrder(orderId).remainingQuantity = quantity;
        expectedQuantities.put(orderId, quantity);
      }
      else {
        assertEquals(isOpen, table.deleteOrder(orderId), "delete at step " + i);
        expectedQuantities.remove(orderId);
        openIds.remove(orderId);
      }

      assertEquals(expectedQuantities.containsKey(orderId), table.getOrder(orderId) != null,
          "order " + orderId + " at step " + i);
      if (!openIds.isEmpty()) {
        long other = openIds.get(random.nextInt(openIds.size()));
        assertOrder(other, expectedQuantities.get(other));
      }
    }

    expectedQuantities.forEach(OrderTableTest.this::assertOrder);
  }

  /**
   * Adds orders with the given ideal slots to a new table and deletes one of them. The others must
   * still be found, and must stay so while they are deleted one by one.
   */
  private void assertDeleteKeepsTheOthers(int deleted, int... idealSlots)
  {
    table = new OrderTable(MAX_OPEN_ORDERS);
    long[] ids = idsWithIdealSlots(idealSlots);
    put(ids);

    List<Long> left = new ArrayList<>();
    for (long id : ids) {
      left.add(id);
    }
    int next = deleted;
    while (!left.isEmpty()) {
      long id = left.remove(next);
      assertTrue(table.deleteOrder(id), "delete of order " + id);
      assertNull(table.getOrder(id), "deleted order " + id);
      for (long other : left) {
        assertHasOrder(other);
      }
      next = 0;
    }
  }

  /**
   * Finds different order IDs that have the given ideal slots in the small table. With the plain
   * mask, slots 3, 3 and 3 give IDs 3, 11 and 19.
   */
  private static long[] idsWithIdealSlots(int... slots)
  {
    OrderTable small = new OrderTable(MAX_OPEN_ORDERS);
    long[] ids = new long[slots.length];
    for (int i = 0; i < slots.length; i++) {
      long id = 0;
      while (small.getIdealSlot(id) != slots[i] || contains(ids, i, id)) {
        id++;
        assertTrue(id < 10_000, "no order ID has ideal slot " + slots[i]);
      }
      ids[i] = id;
    }
    return ids;
  }

  /** Returns whether one of the first {@code count} IDs is the given one. */
  private static boolean contains(long[] ids, int count, long id)
  {
    for (int i = 0; i < count; i++) {
      if (ids[i] == id) {
        return true;
      }
    }
    return false;
  }

  /** Adds an order for each ID. */
  private void put(long... orderIds)
  {
    for (long orderId : orderIds) {
      table.putOrder(event(orderId));
    }
  }

  /** Creates a new order whose fields depend on its ID, so that mixed-up orders are noticed. */
  private static OrderEvent event(long orderId)
  {
    OrderEvent event = new OrderEvent();
    event.type = OrderEvent.TYPE_NEW;
    event.orderId = orderId;
    event.clientId = (int) Math.floorMod(orderId, 1_009L);
    event.symbolId = (int) Math.floorMod(orderId, 1_013L);
    event.side = OrderEvent.SIDE_SELL;
    event.quantity = 1 + Math.floorMod(orderId, 10_007L);
    event.price = 1 + Math.floorMod(orderId, 10_009L);
    return event;
  }

  /** Checks that each order is in the table, exactly as it was added. */
  private void assertHasOrders(long... orderIds)
  {
    for (long orderId : orderIds) {
      assertHasOrder(orderId);
    }
  }

  /** Checks that the order is in the table, exactly as it was added. */
  private void assertHasOrder(long orderId)
  {
    assertOrder(orderId, event(orderId).quantity);
  }

  /** Checks that the order is in the table, with the given quantity and its own other fields. */
  private void assertOrder(long orderId, long quantity)
  {
    OrderTable.Order order = table.getOrder(orderId);
    assertNotNull(order, () -> "order " + orderId + " was not found");
    OrderEvent expected = event(orderId);
    assertEquals(orderId, order.orderId, "order ID");
    assertEquals(expected.clientId, order.clientId, "client");
    assertEquals(expected.symbolId, order.symbolId, "symbol");
    assertEquals(expected.side, order.side, "side");
    assertEquals(quantity, order.remainingQuantity, "remaining quantity");
    assertEquals(expected.price, order.price, "price");
  }

  /** Checks that the ID's ideal slot is one of the small table's slots. */
  private void assertIdealSlotInRange(long orderId)
  {
    int slot = table.getIdealSlot(orderId);
    assertTrue(slot >= 0 && slot < SLOTS, "order " + orderId + " has ideal slot " + slot);
  }
}
