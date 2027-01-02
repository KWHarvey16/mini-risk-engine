package riskengine.aeron;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

import io.aeron.Aeron;
import io.aeron.CommonContext;
import io.aeron.ExclusivePublication;
import io.aeron.Image;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import riskengine.LatencyRecorder;
import riskengine.OrderEvent;

/** Tests what happens when something goes wrong with the messages, with both ends in this JVM. */
@Timeout(value = 30, threadMode = SEPARATE_THREAD)
class AeronLinkTest
{

  /** The media driver. */
  private MediaDriver driver;
  /** The connection to it. */
  private Aeron aeron;
  /** The sending side of the replies. */
  private ExclusivePublication sender;
  /** The receiving side of the replies. */
  private Image image;

  /** Opens the stream of replies. */
  @BeforeEach
  void open() throws InterruptedException
  {
    String directory = CommonContext.generateRandomDirName();
    driver = AeronLink.startDriver(directory);
    aeron = AeronLink.connect(directory);
    sender = AeronLink.sender(aeron, AeronLink.REPLIES);
    Subscription receiver = AeronLink.receiver(aeron, AeronLink.REPLIES);
    image = AeronLink.awaitConnected(aeron, sender, receiver, ProcessHandle.current());
  }

  /** Closes everything. */
  @AfterEach
  void close()
  {
    aeron.close();
    driver.close();
  }

  /** A missing reply fails the run, instead of only being printed by Aeron. */
  @Test
  void reportsAMissingReply()
  {
    sendReply(0);
    sendReply(2);
    ReplyReceiver receiver = new ReplyReceiver(new LatencyRecorder(System::nanoTime, 0, 3));

    Throwable thrown = assertThrows(IllegalStateException.class,
        () -> AeronLink.receive(image, receiver, 2));
    assertEquals("expected reply 1, but got 2", thrown.getCause().getMessage());
  }

  /** Messages sent before the sender stopped are handled, and then the stop is reported. */
  @Test
  void reportsASenderThatStops()
  {
    sendReply(0);
    sender.close();
    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, 0, 3);

    Throwable thrown = assertThrows(IllegalStateException.class,
        () -> AeronLink.receive(image, new ReplyReceiver(recorder), 3));
    assertEquals("the other process stopped after 1 of 3 messages", thrown.getMessage());
  }

  /** Sends one reply. */
  private void sendReply(long sequence)
  {
    OrderEvent event = new OrderEvent();
    event.sequence = sequence;
    event.intendedTime = System.nanoTime();
    new ReplySender(sender, Long.MAX_VALUE).onEvent(event, sequence, true);
  }
}
