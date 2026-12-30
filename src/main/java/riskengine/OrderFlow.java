package riskengine;

import java.util.SplittableRandom;

/**
 * Decides what the simulated clients send: new orders, and fills and cancels of orders that are
 * still open. The same seed always gives the same events. It allocates nothing after construction,
 * so that any garbage in a measurement comes from the code being measured.
 */
public final class OrderFlow
{

  /** Number of clients. */
  public static final int CLIENTS = 16;
  /** Number of symbols. */
  public static final int SYMBOLS = 64;
  /** Most orders open at once. The flow soon gets close to this and stays there. */
  public static final int MAX_OPEN_ORDERS = 1_024;
  /** Every client's order quantity limit. About 1% of new orders are above it. */
  public static final long MAX_ORDER_QUANTITY = 1_000;

  /** The source of every random choice. */
  private final SplittableRandom random;

  /** IDs of the open orders, in no particular order. */
  private final long[] orderIds = new long[MAX_OPEN_ORDERS];
  /** Client of each open order. */
  private final int[] clientIds = new int[MAX_OPEN_ORDERS];
  /** Symbol of each open order. */
  private final int[] symbolIds = new int[MAX_OPEN_ORDERS];
  /** Side of each open order. */
  private final byte[] sides = new byte[MAX_OPEN_ORDERS];
  /** Shares not filled yet of each open order. */
  private final long[] remaining = new long[MAX_OPEN_ORDERS];
  /** Price of each open order. */
  private final long[] prices = new long[MAX_OPEN_ORDERS];

  /** How many orders are open; they use the first entries of the arrays. */
  private int openCount;
  /** The ID given to the latest new order. */
  private long lastOrderId;

  /**
   * Creates a flow with no open orders.
   *
   * @param seed decides every event that follows
   */
  public OrderFlow(long seed)
  {
    random = new SplittableRandom(seed);
  }

  /**
   * Creates limits that match this flow: only the oversized orders are rejected.
   *
   * @return limits for {@link #CLIENTS} clients
   */
  public static RiskLimits limits()
  {
    RiskLimits limits = new RiskLimits(CLIENTS);
    for (int client = 0; client < CLIENTS; client++) {
      limits.set(client, MAX_ORDER_QUANTITY, RiskLimits.ABSOLUTE_MAX_POSITION,
          RiskLimits.ABSOLUTE_MAX_EXPOSURE);
    }
    return limits;
  }

  /**
   * Fills in the next event. Sequence, intended time and result are left alone.
   *
   * @param event the event to overwrite
   */
  public void next(OrderEvent event)
  {
    boolean isNew = openCount < MAX_OPEN_ORDERS && random.nextInt(100) < 50;
    if (isNew || openCount == 0) {
      nextNewOrder(event);
    }
    else {
      nextFillOrCancel(event);
    }
  }

  /**
   * Fills in a new order, and remembers it unless it is too large to be accepted.
   *
   * @param event the event to overwrite
   */
  private void nextNewOrder(OrderEvent event)
  {
    event.type = OrderEvent.TYPE_NEW;
    event.orderId = ++lastOrderId;
    event.clientId = random.nextInt(CLIENTS);
    event.symbolId = random.nextInt(SYMBOLS);
    event.side = random.nextBoolean() ? OrderEvent.SIDE_BUY : OrderEvent.SIDE_SELL;
    event.price = random.nextLong(10, 500) * OrderEvent.PRICE_SCALE;
    if (random.nextInt(100) == 0) {
      event.quantity = MAX_ORDER_QUANTITY + 1;
      return;
    }
    event.quantity = random.nextLong(1, MAX_ORDER_QUANTITY + 1);

    orderIds[openCount] = event.orderId;
    clientIds[openCount] = event.clientId;
    symbolIds[openCount] = event.symbolId;
    sides[openCount] = event.side;
    remaining[openCount] = event.quantity;
    prices[openCount] = event.price;
    openCount++;
  }

  /**
   * Fills in a full fill, partial fill or cancel of a random open order.
   *
   * @param event the event to overwrite
   */
  private void nextFillOrCancel(OrderEvent event)
  {
    int index = random.nextInt(openCount);
    event.orderId = orderIds[index];
    event.clientId = clientIds[index];
    event.symbolId = symbolIds[index];
    event.side = sides[index];
    event.price = prices[index];

    int choice = random.nextInt(100);
    if (choice < 30) {
      event.type = OrderEvent.TYPE_CANCEL;
      event.quantity = 0;
      close(index);
      return;
    }
    event.type = OrderEvent.TYPE_FILL;
    event.quantity = choice < 65 ? remaining[index] : random.nextLong(1, remaining[index] + 1);
    remaining[index] -= event.quantity;
    if (remaining[index] == 0) {
      close(index);
    }
  }

  /**
   * Forgets an open order by moving the last one into its place.
   *
   * @param index the order's index in the arrays
   */
  private void close(int index)
  {
    openCount--;
    orderIds[index] = orderIds[openCount];
    clientIds[index] = clientIds[openCount];
    symbolIds[index] = symbolIds[openCount];
    sides[index] = sides[openCount];
    remaining[index] = remaining[openCount];
    prices[index] = prices[openCount];
  }
}
