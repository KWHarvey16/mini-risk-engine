package riskengine.aeron;

import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.Header;
import org.agrona.DirectBuffer;
import riskengine.LatencyRecorder;
import riskengine.OrderEvent;

/** Records each reply in the generator's process, and checks that none is missing. */
final class ReplyReceiver implements FragmentHandler
{

  /** Records the latency and counts the results. */
  private final LatencyRecorder recorder;

  /** The current reply, reused for all of them. */
  private final OrderEvent event = new OrderEvent();

  /** Sequence of the next reply. */
  private long nextSequence;

  /**
   * Creates a receiver.
   *
   * @param recorder records the latency; from now on only the receiving thread may use it
   */
  ReplyReceiver(LatencyRecorder recorder)
  {
    this.recorder = recorder;
  }

  /**
   * Records one reply.
   *
   * @param buffer holds the reply
   * @param offset where the reply starts
   * @param length bytes in the reply
   * @param header not used
   * @throws IllegalStateException if a reply is missing or out of order
   */
  @Override
  public void onFragment(DirectBuffer buffer, int offset, int length, Header header)
  {
    OrderCodec.readReply(buffer, offset, event);
    if (event.sequence != nextSequence) {
      throw new IllegalStateException(
          "expected reply " + nextSequence + ", but got " + event.sequence);
    }
    nextSequence++;
    recorder.onEvent(event, event.sequence, false);
  }
}
