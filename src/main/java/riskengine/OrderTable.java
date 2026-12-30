package riskengine;

import java.util.Arrays;

/**
 * The open orders, found by order ID. This is a hash table with linear probing: an order goes in
 * its ideal slot, or in the next empty slot after it, wrapping from the last slot to the first. A
 * search starts at the ideal slot and stops at the first empty one, so deleting an order moves
 * later orders back to close the gap.
 *
 * <p>Everything is allocated in the constructor, and the {@link Order} objects are reused. The
 * table uses no locks, so only one thread may use it.
 */
public final class OrderTable
{
  /** Returned by {@link #findSlot} when the order is not in the table. */
  private static final int NOT_FOUND = -1;

  /** The order ID in each slot. Means nothing if the slot is empty. */
  private final long[] orderIds;
  /** Whether each slot is empty. Needed because every {@code long} is a valid order ID. */
  private final boolean[] isEmpty;
  /** The object for each slot, whether or not it is empty. No two slots share an object. */
  private final Order[] orders;
  /** Number of slots, a power of two. */
  private final int numSlots;
  /** One less than the number of slots. Keeps the bits of a number that form a slot index. */
  private final int slotMask;

  /**
   * Creates an empty table. The number of slots is the smallest power of two that is at least twice
   * {@code maxOpenOrders}. The extra slots keep searches short, and are not room for more orders.
   *
   * @param maxOpenOrders the most orders that will be open at once, from 1 to 2^29. The table does
   *     not enforce it: see {@link #putOrder}
   */
  public OrderTable(int maxOpenOrders)
  {
    numSlots = getPowerOfTwo(maxOpenOrders * 2);
    slotMask = numSlots - 1;
    orderIds = new long[numSlots];
    isEmpty = new boolean[numSlots];
    Arrays.fill(isEmpty, true);
    orders = new Order[numSlots];
    for (int a = 0; a < numSlots; a++) {
      orders[a] = allocateOrder();
    }
  }

  /**
   * Adds an order, copying what it needs from the event, which can then be reused. The table checks
   * nothing: the caller must first make sure that the order ID is not in the table and that fewer
   * than the maximum number of orders are open. If every slot is in use, this never returns.
   *
   * @param event the new order
   */
  public void putOrder(OrderEvent event)
  {
    int slot = getIdealSlot(event.orderId);
    while (!isEmpty[slot]) {
      slot = getNextSlot(slot);
    }

    isEmpty[slot] = false;
    orderIds[slot] = event.orderId;
    Order order = orders[slot];
    assignOrder(order, event);
  }

  /**
   * Finds an order. Changes to the returned object change the order in the table. Do not use the
   * object after deleting the order, because {@link #putOrder} reuses it.
   *
   * @param orderId the ID of the order to find
   * @return the order, or null if it is not in the table
   */
  public Order getOrder(long orderId)
  {
    int slot = findSlot(orderId);
    return slot == NOT_FOUND ? null : orders[slot];
  }

  /**
   * Determines if the table has an order for the given ID.
   * 
   * @param orderId The order ID.
   * @return True if found.
   */
  public boolean hasOrder(long orderId)
  {
    return getOrder(orderId) != null;
  }

  /**
   * Deletes an order, and moves later orders back where needed so that searches still find them.
   *
   * @param orderId the ID of the order to delete
   * @return true if the order was deleted, or false if it was not in the table
   */
  public boolean deleteOrder(long orderId)
  {
    int gap = findSlot(orderId);
    if (gap == NOT_FOUND) {
      return false;
    }

    // The order's fields need no clearing: the next order to use the object overwrites them.
    int scan = getNextSlot(gap);
    while (!isEmpty[scan]) {
      int idealScanSlot = getIdealSlot(orderIds[scan]);
      int stepsToIdeal = (scan - idealScanSlot) & slotMask;
      int stepsToGap = (scan - gap) & slotMask;

      if (stepsToGap <= stepsToIdeal) {
        swapOrders(scan, gap);
        gap = scan;
      }

      scan = getNextSlot(scan);
    }

    isEmpty[gap] = true;
    return true;
  }

  /**
   * Searches for an order, from its ideal slot to the first empty slot.
   *
   * @param orderId the ID of the order to find
   * @return the order's slot, or {@link #NOT_FOUND} if it is not in the table
   */
  private int findSlot(long orderId)
  {
    int slot = getIdealSlot(orderId);
    while (!isEmpty[slot]) {
      if (orderIds[slot] == orderId) {
        return slot;
      }
      slot = getNextSlot(slot);
    }
    return NOT_FOUND;
  }

  /**
   * Swaps the order IDs and objects of two slots, neither of which is marked empty. The objects are
   * swapped, not copied, so that each one still belongs to exactly one slot.
   *
   * @param slotA one slot
   * @param slotB the other slot
   */
  private void swapOrders(int slotA, int slotB)
  {
    long tmpOrderId = orderIds[slotA];
    Order tmpOrder = orders[slotA];

    orderIds[slotA] = orderIds[slotB];
    orders[slotA] = orders[slotB];

    orderIds[slotB] = tmpOrderId;
    orders[slotB] = tmpOrder;
  }

  /**
   * Returns the ideal slot for an order ID: the first slot to check when looking for the order, or
   * for a place to put it.
   *
   * @param orderId any order ID, including zero and negative numbers
   * @return the slot, from 0 to the number of slots - 1
   */
  int getIdealSlot(long orderId)
  {
    return (int) (orderId & slotMask);
  }

  /**
   * Returns the slot after the given one. The first slot comes after the last.
   *
   * @param slot the current slot
   * @return the next slot
   */
  private int getNextSlot(int slot)
  {
    return (slot + 1) & slotMask;
  }

  /**
   * Calculates the smallest power of two that is greater than or equal to a positive integer.
   *
   * @param positiveInt an integer from 1 to 2^30
   * @return the power of two
   */
  int getPowerOfTwo(int positiveInt)
  {
    int powerOfTwo = 1;
    for (int p = 0; p < 30; p++) {
      if (powerOfTwo >= positiveInt) {
        return powerOfTwo;
      }
      powerOfTwo <<= 1;
    }
    return powerOfTwo;
  }

  /**
   * Creates the object for one slot. Used only by the constructor.
   *
   * @return a new object with no values set
   */
  private Order allocateOrder()
  {
    Order order = new Order();
    return order;
  }

  /**
   * Copies a new order's fields from the event, with its whole quantity remaining.
   *
   * @param order the object to overwrite
   * @param event the new order
   */
  private void assignOrder(Order order, OrderEvent event)
  {
    order.orderId = event.orderId;
    order.clientId = event.clientId;
    order.symbolId = event.symbolId;
    order.side = event.side;
    order.remainingQuantity = event.quantity;
    order.price = event.price;
  }

  /** An open order. The table creates these objects in advance and reuses them. */
  public static class Order
  {
    /** Identifies the order. */
    public long orderId;
    /** The client whose exposure the order reserves. */
    public int clientId;
    /** The symbol being bought or sold. */
    public int symbolId;
    /** {@link OrderEvent#SIDE_BUY} or {@link OrderEvent#SIDE_SELL}. */
    public byte side;
    /** Shares not filled yet. */
    public long remainingQuantity;
    /** The order's own price, at which its exposure was reserved and is released. */
    public long price;
  }
}
