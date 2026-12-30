package riskengine;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests writing and replaying a journal, without the pipeline. */
class JournalTest
{

  /** Holds the journal. */
  @TempDir
  private Path directory;

  /** The journal file, which each test creates. */
  private Path file;

  /** Chooses the file name. */
  @BeforeEach
  void setUp()
  {
    file = directory.resolve("journal");
  }

  /** Every input field comes back unchanged, including extreme values, and the result does not. */
  @Test
  void replaysEveryField() throws IOException
  {
    OrderEvent event = new OrderEvent();
    event.sequence = Long.MAX_VALUE;
    event.intendedTime = Long.MIN_VALUE;
    event.type = Byte.MIN_VALUE;
    event.orderId = -2;
    event.clientId = Integer.MAX_VALUE;
    event.symbolId = Integer.MIN_VALUE;
    event.side = Byte.MAX_VALUE;
    event.quantity = 0x0102_0304_0506_0708L;
    event.price = -3;
    event.result = OrderEvent.RESULT_ACCEPT;
    try (Journal journal = new Journal(file, 1)) {
      journal.append(event);
    }

    long count = Journal.replay(file, replayed -> {
      assertEquals(Long.MAX_VALUE, replayed.sequence);
      assertEquals(Long.MIN_VALUE, replayed.intendedTime);
      assertEquals(Byte.MIN_VALUE, replayed.type);
      assertEquals(-2, replayed.orderId);
      assertEquals(Integer.MAX_VALUE, replayed.clientId);
      assertEquals(Integer.MIN_VALUE, replayed.symbolId);
      assertEquals(Byte.MAX_VALUE, replayed.side);
      assertEquals(0x0102_0304_0506_0708L, replayed.quantity);
      assertEquals(-3, replayed.price);
      assertEquals(OrderEvent.RESULT_NONE, replayed.result);
    });
    assertEquals(1, count);
  }

  /** Events come back in order, and the unused part of the file is not mistaken for events. */
  @Test
  void replaysInOrderAndStopsAtTheUnusedPart() throws IOException
  {
    writeEvents(3, 10);

    assertEquals(List.of(0L, 1L, 2L), replayedSequences());
  }

  /** A journal without events is valid. */
  @Test
  void replaysNothingFromAnEmptyJournal() throws IOException
  {
    writeEvents(0, 10);

    assertEquals(List.of(), replayedSequences());
  }

  /** A record whose marker was never written is ignored, even though its other fields are there. */
  @Test
  void ignoresARecordThatIsNotComplete() throws IOException
  {
    writeEvents(3, 10);
    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.WRITE)) {
      channel.write(ByteBuffer.allocate(Integer.BYTES),
          Journal.HEADER_SIZE + 2 * Journal.RECORD_SIZE + Journal.MARKER);
    }

    assertEquals(List.of(0L, 1L), replayedSequences());
  }

  /** A full journal refuses another event and keeps the ones it has. */
  @Test
  void refusesAnEventWhenFull() throws IOException
  {
    try (Journal journal = new Journal(file, 1)) {
      journal.append(new OrderEvent());
      assertThrows(IllegalStateException.class, () -> journal.append(new OrderEvent()));
    }

    assertEquals(List.of(0L), replayedSequences());
  }

  /** An existing journal is never overwritten. */
  @Test
  void refusesAnExistingFile() throws IOException
  {
    writeEvents(3, 3);
    byte[] before = Files.readAllBytes(file);

    assertThrows(FileAlreadyExistsException.class, () -> new Journal(file, 3));
    assertArrayEquals(before, Files.readAllBytes(file));
  }

  /** Files that are too short or start with something else are refused. */
  @Test
  void refusesAFileThatIsNotAJournal() throws IOException
  {
    Files.write(file, new byte[0]);
    assertThrows(IOException.class, this::replayedSequences);

    Files.write(file, new byte[Journal.HEADER_SIZE + Journal.RECORD_SIZE]);
    assertThrows(IOException.class, this::replayedSequences);
  }

  /** The capacity must leave room for an event. */
  @Test
  void refusesACapacityBelowOne()
  {
    assertThrows(IllegalArgumentException.class, () -> new Journal(file, 0));
  }

  /** Creates the journal with some events, whose sequences start at 0. */
  private void writeEvents(int count, int capacity) throws IOException
  {
    OrderEvent event = new OrderEvent();
    try (Journal journal = new Journal(file, capacity)) {
      for (int i = 0; i < count; i++) {
        event.sequence = i;
        journal.append(event);
      }
    }
  }

  /** Replays the journal and returns the sequence of each event. */
  private List<Long> replayedSequences() throws IOException
  {
    List<Long> sequences = new ArrayList<>();
    long count = Journal.replay(file, event -> sequences.add(event.sequence));
    assertEquals(sequences.size(), count);
    return sequences;
  }
}
