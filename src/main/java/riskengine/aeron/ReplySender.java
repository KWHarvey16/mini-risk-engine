package riskengine.aeron;

import io.aeron.ExclusivePublication;
import io.aeron.logbuffer.BufferClaim;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import riskengine.LastHandler;
import riskengine.OrderEvent;

/** The engine's last handler: sends each result back to the generator's process. */
final class ReplySender implements LastHandler
{

  /** Where the replies go. */
  private final ExclusivePublication replies;

  /** Sequence of the last message. */
  private final long lastSequence;

  /** The reserved space for the current reply, reused for all of them. */
  private final BufferClaim claim = new BufferClaim();

  /** Opened when the last reply has been sent. */
  private final CountDownLatch done = new CountDownLatch(1);

  /**
   * Creates a sender for one run.
   *
   * @param replies where the replies go; from now on only the handler's thread may use it
   * @param messages how many messages the run has
   */
  ReplySender(ExclusivePublication replies, long messages)
  {
    this.replies = replies;
    lastSequence = messages - 1;
  }

  @Override
  public void onEvent(OrderEvent event, long ringSequence, boolean endOfBatch)
  {
    AeronLink.claim(replies, OrderCodec.REPLY_SIZE, claim);
    OrderCodec.writeReply(event, claim.buffer(), claim.offset());
    claim.commit();

    if (event.sequence == lastSequence) {
      done.countDown();
    }
  }

  @Override
  public boolean awaitLast(long timeoutMillis) throws InterruptedException
  {
    return done.await(timeoutMillis, TimeUnit.MILLISECONDS);
  }
}
