package riskengine.aeron;

import java.nio.ByteOrder;
import org.agrona.DirectBuffer;
import org.agrona.MutableDirectBuffer;
import riskengine.OrderEvent;

/**
 * The format of the messages between the two processes. An order goes to the engine, and a reply
 * comes back. Both have a fixed size and a fixed byte order. Every method copies primitives between
 * an event and a buffer, and allocates nothing.
 */
final class OrderCodec
{

  /** Bytes in an order. */
  static final int ORDER_SIZE = 50;
  /** Bytes in a reply. */
  static final int REPLY_SIZE = 17;

  /** Offset of the sequence, in both messages. */
  private static final int SEQUENCE = 0;
  /** Offset of the intended time, in both messages. */
  private static final int INTENDED_TIME = 8;
  /** Offset of the result in a reply. */
  private static final int RESULT = 16;
  /** Offset of the order ID in an order. */
  private static final int ORDER_ID = 16;
  /** Offset of the quantity in an order. */
  private static final int QUANTITY = 24;
  /** Offset of the price in an order. */
  private static final int PRICE = 32;
  /** Offset of the client ID in an order. */
  private static final int CLIENT_ID = 40;
  /** Offset of the symbol ID in an order. */
  private static final int SYMBOL_ID = 44;
  /** Offset of the event type in an order. */
  private static final int TYPE = 48;
  /** Offset of the side in an order. */
  private static final int SIDE = 49;

  /** The byte order of every number. */
  private static final ByteOrder BYTE_ORDER = ByteOrder.LITTLE_ENDIAN;

  /** Not used: this class has only static methods. */
  private OrderCodec()
  {
  }

  /**
   * Writes an order: everything in the event except its result.
   *
   * @param event the event to copy
   * @param buffer where to write
   * @param offset where the message starts
   */
  static void writeOrder(OrderEvent event, MutableDirectBuffer buffer, int offset)
  {
    buffer.putLong(offset + SEQUENCE, event.sequence, BYTE_ORDER);
    buffer.putLong(offset + INTENDED_TIME, event.intendedTime, BYTE_ORDER);
    buffer.putLong(offset + ORDER_ID, event.orderId, BYTE_ORDER);
    buffer.putLong(offset + QUANTITY, event.quantity, BYTE_ORDER);
    buffer.putLong(offset + PRICE, event.price, BYTE_ORDER);
    buffer.putInt(offset + CLIENT_ID, event.clientId, BYTE_ORDER);
    buffer.putInt(offset + SYMBOL_ID, event.symbolId, BYTE_ORDER);
    buffer.putByte(offset + TYPE, event.type);
    buffer.putByte(offset + SIDE, event.side);
  }

  /**
   * Reads an order, except its sequence and intended time. The result is left alone.
   *
   * @param buffer what to read
   * @param offset where the message starts
   * @param event the event to overwrite
   */
  static void readOrder(DirectBuffer buffer, int offset, OrderEvent event)
  {
    event.orderId = buffer.getLong(offset + ORDER_ID, BYTE_ORDER);
    event.quantity = buffer.getLong(offset + QUANTITY, BYTE_ORDER);
    event.price = buffer.getLong(offset + PRICE, BYTE_ORDER);
    event.clientId = buffer.getInt(offset + CLIENT_ID, BYTE_ORDER);
    event.symbolId = buffer.getInt(offset + SYMBOL_ID, BYTE_ORDER);
    event.type = buffer.getByte(offset + TYPE);
    event.side = buffer.getByte(offset + SIDE);
  }

  /**
   * Writes a reply: the event's sequence, intended time and result.
   *
   * @param event the event to copy
   * @param buffer where to write
   * @param offset where the message starts
   */
  static void writeReply(OrderEvent event, MutableDirectBuffer buffer, int offset)
  {
    buffer.putLong(offset + SEQUENCE, event.sequence, BYTE_ORDER);
    buffer.putLong(offset + INTENDED_TIME, event.intendedTime, BYTE_ORDER);
    buffer.putByte(offset + RESULT, event.result);
  }

  /**
   * Reads a reply. The event's other fields are left alone.
   *
   * @param buffer what to read
   * @param offset where the message starts
   * @param event the event to overwrite
   */
  static void readReply(DirectBuffer buffer, int offset, OrderEvent event)
  {
    event.sequence = sequence(buffer, offset);
    event.intendedTime = intendedTime(buffer, offset);
    event.result = buffer.getByte(offset + RESULT);
  }

  /**
   * Reads the sequence of an order or a reply.
   *
   * @param buffer what to read
   * @param offset where the message starts
   * @return the sequence
   */
  static long sequence(DirectBuffer buffer, int offset)
  {
    return buffer.getLong(offset + SEQUENCE, BYTE_ORDER);
  }

  /**
   * Reads the intended time of an order or a reply.
   *
   * @param buffer what to read
   * @param offset where the message starts
   * @return the intended time, on the generator's clock
   */
  static long intendedTime(DirectBuffer buffer, int offset)
  {
    return buffer.getLong(offset + INTENDED_TIME, BYTE_ORDER);
  }
}
