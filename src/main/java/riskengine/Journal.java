package riskengine;

import com.lmax.disruptor.EventHandler;
import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.function.Consumer;

/**
 * The first handler: appends each input event to a memory-mapped file, before the risk handler sees
 * it. {@link #replay} reads the events back, and giving them to a new risk handler with the same
 * limits and sizes rebuilds the same state. Results are not stored, because replaying gives them
 * again.
 *
 * <p>The file is never forced to disk. The operating system keeps what was written if this process
 * crashes or is killed, but a power loss or a crash of the operating system can lose events.
 *
 * <p>The file is a header followed by records of a fixed size. Each record ends with a marker that
 * is written after its other fields, so a record that was only partly written has no marker. The
 * file gets its full size when it is created, and the unused part is all zeros.
 */
public final class Journal implements EventHandler<OrderEvent>, AutoCloseable
{

  /** Bytes before the first record. */
  static final int HEADER_SIZE = 64;
  /** Bytes per record: one cache line, so that no record is split between two memory pages. */
  static final int RECORD_SIZE = 64;

  /** Offset of the event's sequence in a record. */
  private static final int SEQUENCE = 0;
  /** Offset of the intended time. */
  private static final int INTENDED_TIME = 8;
  /** Offset of the order ID. */
  private static final int ORDER_ID = 16;
  /** Offset of the quantity. */
  private static final int QUANTITY = 24;
  /** Offset of the price. */
  private static final int PRICE = 32;
  /** Offset of the client ID. */
  private static final int CLIENT_ID = 40;
  /** Offset of the symbol ID. */
  private static final int SYMBOL_ID = 44;
  /** Offset of the event type. */
  private static final int TYPE = 48;
  /** Offset of the side. */
  private static final int SIDE = 49;
  /** Offset of the marker that shows that the record is complete. */
  static final int MARKER = 52;

  /** The marker of a complete record. Any value but zero would do. */
  private static final int COMPLETE = 1;
  /** The first eight bytes of a journal: "RISKJNL" and the format's version, 1. */
  private static final long FILE_ID = 0x014C_4E4A_4B53_4952L;

  /** A {@code long} in the file. The byte order is fixed, so any machine can read the file. */
  private static final ValueLayout.OfLong LONG = ValueLayout.JAVA_LONG
      .withOrder(ByteOrder.LITTLE_ENDIAN);
  /** An {@code int} in the file. */
  private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT
      .withOrder(ByteOrder.LITTLE_ENDIAN);
  /** Reads and writes markers in a fixed order relative to the record's other fields. */
  private static final VarHandle MARKER_HANDLE = INT.varHandle();

  /** Keeps the file mapped until {@link #close}. */
  private final Arena arena;

  /** The whole file. */
  private final MemorySegment file;

  /** Where the next record goes, in bytes from the start of the file. */
  private long nextOffset = HEADER_SIZE;

  /**
   * Creates a journal file. Zeros are written to all of it, so that the disk space is reserved and
   * the memory pages are ready before the first event.
   *
   * @param path the file to create, which must not exist yet
   * @param capacity the most events that it can hold
   * @throws IOException if the file exists already or cannot be created
   * @throws IllegalArgumentException if the capacity is less than 1
   */
  public Journal(Path path, long capacity) throws IOException
  {
    if (capacity < 1) {
      throw new IllegalArgumentException("capacity must be at least 1, but was " + capacity);
    }
    long size = Math.addExact(HEADER_SIZE, Math.multiplyExact(capacity, RECORD_SIZE));
    // Shared, because the thread that creates and closes the journal is not the one that writes.
    arena = Arena.ofShared();
    try (FileChannel channel = FileChannel.open(path, StandardOpenOption.CREATE_NEW,
        StandardOpenOption.READ, StandardOpenOption.WRITE)) {
      file = channel.map(FileChannel.MapMode.READ_WRITE, 0, size, arena);
      file.fill((byte) 0);
      file.set(LONG, 0, FILE_ID);
    }
    catch (IOException | RuntimeException exception) {
      arena.close();
      throw exception;
    }
  }

  @Override
  public void onEvent(OrderEvent event, long ringSequence, boolean endOfBatch)
  {
    append(event);
  }

  /**
   * Adds an event to the end of the journal. Only one thread may call this.
   *
   * @param event the event to copy; its result is ignored
   * @throws IllegalStateException if the journal is full or closed
   */
  public void append(OrderEvent event)
  {
    long offset = nextOffset;
    if (offset == file.byteSize()) {
      throw new IllegalStateException("the journal is full");
    }

    file.set(LONG, offset + SEQUENCE, event.sequence);
    file.set(LONG, offset + INTENDED_TIME, event.intendedTime);
    file.set(LONG, offset + ORDER_ID, event.orderId);
    file.set(LONG, offset + QUANTITY, event.quantity);
    file.set(LONG, offset + PRICE, event.price);
    file.set(INT, offset + CLIENT_ID, event.clientId);
    file.set(INT, offset + SYMBOL_ID, event.symbolId);
    file.set(ValueLayout.JAVA_BYTE, offset + TYPE, event.type);
    file.set(ValueLayout.JAVA_BYTE, offset + SIDE, event.side);
    // A release write: neither the compiler nor the processor may move the writes above past it.
    MARKER_HANDLE.setRelease(file, offset + MARKER, COMPLETE);
    nextOffset = offset + RECORD_SIZE;
  }

  /** Unmaps the file, which keeps its full size. Appending after this fails. */
  @Override
  public void close()
  {
    arena.close();
  }

  /**
   * Reads the events in a journal in order, up to the first record that is not complete. To rebuild
   * the risk state, pass a new handler's {@link RiskHandler#onEvent}.
   *
   * @param path the journal file, which is not changed
   * @param consumer receives each event, with no result. The same object is reused for all of them
   * @return the number of events
   * @throws IOException if the file cannot be read or is not a journal
   */
  public static long replay(Path path, Consumer<OrderEvent> consumer) throws IOException
  {
    try (Arena arena = Arena.ofConfined();
        FileChannel channel = FileChannel.open(path, StandardOpenOption.READ)) {
      MemorySegment file = channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size(), arena);
      if (file.byteSize() < HEADER_SIZE || file.get(LONG, 0) != FILE_ID) {
        throw new IOException("not a journal, or not completely created: " + path);
      }

      OrderEvent event = new OrderEvent();
      long count = 0;
      long offset = HEADER_SIZE;
      while (offset + RECORD_SIZE <= file.byteSize()
          && (int) MARKER_HANDLE.getAcquire(file, offset + MARKER) == COMPLETE) {
        event.sequence = file.get(LONG, offset + SEQUENCE);
        event.intendedTime = file.get(LONG, offset + INTENDED_TIME);
        event.orderId = file.get(LONG, offset + ORDER_ID);
        event.quantity = file.get(LONG, offset + QUANTITY);
        event.price = file.get(LONG, offset + PRICE);
        event.clientId = file.get(INT, offset + CLIENT_ID);
        event.symbolId = file.get(INT, offset + SYMBOL_ID);
        event.type = file.get(ValueLayout.JAVA_BYTE, offset + TYPE);
        event.side = file.get(ValueLayout.JAVA_BYTE, offset + SIDE);
        event.result = OrderEvent.RESULT_NONE;
        consumer.accept(event);
        count++;
        offset += RECORD_SIZE;
      }
      return count;
    }
  }
}
