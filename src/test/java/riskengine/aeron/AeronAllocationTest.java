package riskengine.aeron;

import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;
import static riskengine.Allocations.MESSAGES;
import static riskengine.Allocations.assertAllocatesNothing;

import io.aeron.Aeron;
import io.aeron.CommonContext;
import io.aeron.ExclusivePublication;
import io.aeron.Image;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import io.aeron.logbuffer.FragmentHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import riskengine.LatencyRecorder;
import riskengine.OrderEvent;
import riskengine.OrderFlow;

/** Checks that messages between the two processes allocate nothing. */
@Timeout(value = 30, threadMode = SEPARATE_THREAD)
class AeronAllocationTest
{

  /**
   * Sending an order and a reply over Aeron and receiving them allocates nothing. One thread does
   * all of it, one message at a time.
   */
  @Test
  void aeronMessagesAllocateNothing() throws InterruptedException
  {
    String directory = CommonContext.generateRandomDirName();
    try (MediaDriver driver = AeronLink.startDriver(directory);
        Aeron aeron = AeronLink.connect(directory);
        ExclusivePublication orders = AeronLink.sender(aeron, AeronLink.ORDERS);
        Subscription orderInput = AeronLink.receiver(aeron, AeronLink.ORDERS);
        ExclusivePublication replies = AeronLink.sender(aeron, AeronLink.REPLIES);
        Subscription replyInput = AeronLink.receiver(aeron, AeronLink.REPLIES)) {
      ProcessHandle self = ProcessHandle.current();
      Image orderImage = AeronLink.awaitConnected(aeron, orders, orderInput, self);
      Image replyImage = AeronLink.awaitConnected(aeron, replies, replyInput, self);
      OrderSender sender = new OrderSender(new OrderFlow(1), orders);
      ReplySender replySender = new ReplySender(replies, Long.MAX_VALUE);
      ReplyReceiver replyReceiver = new ReplyReceiver(
          new LatencyRecorder(System::nanoTime, 0, Long.MAX_VALUE));
      OrderEvent event = new OrderEvent();
      FragmentHandler orderReader = (buffer, offset, length, header) -> {
        event.sequence = OrderCodec.sequence(buffer, offset);
        event.intendedTime = OrderCodec.intendedTime(buffer, offset);
        OrderCodec.readOrder(buffer, offset, event);
      };
      long[] sequence = { 0 };
      int[] polled = { 0 };

      assertAllocatesNothing(() -> {
        for (int i = 0; i < MESSAGES; i++) {
          sender.send(sequence[0]++, System.nanoTime());
          polled[0] = 0;
          while (polled[0] == 0) {
            polled[0] = orderImage.poll(orderReader, 1);
          }
          replySender.onEvent(event, i, true);
          polled[0] = 0;
          while (polled[0] == 0) {
            polled[0] = replyImage.poll(replyReceiver, 1);
          }
        }
      });
    }
  }
}
