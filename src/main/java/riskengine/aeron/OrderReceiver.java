package riskengine.aeron;

import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.Header;
import org.agrona.DirectBuffer;
import riskengine.EventSource;
import riskengine.OrderEvent;
import riskengine.OrderFlow;
import riskengine.Pipeline;

/**
 * Passes each order from the generator's process to the engine's ring buffer. The pipeline asks for
 * the event's contents while {@link #onFragment} is running, so the order is copied only once, from
 * shared memory to the ring buffer.
 */
final class OrderReceiver implements FragmentHandler, EventSource
{

  /** Where the orders go. Set by {@link #connect}. */
  private Pipeline pipeline;

  /** The buffer that holds the current order. */
  private DirectBuffer buffer;

  /** Where the current order starts. */
  private int offset;

  /** Creates a receiver. It needs {@link #connect} before the first order. */
  OrderReceiver()
  {
  }

  /**
   * Sets where the orders go. This is not a constructor parameter because the pipeline needs the
   * receiver first.
   *
   * @param target the pipeline that was created with this receiver as its source
   */
  void connect(Pipeline target)
  {
    pipeline = target;
  }

  @Override
  public void onFragment(DirectBuffer message, int start, int length, Header header)
  {
    buffer = message;
    offset = start;
    pipeline.send(OrderCodec.sequence(message, start), OrderCodec.intendedTime(message, start));
  }

  /**
   * Copies the current order into the event. The risk handler trusts the client and symbol of a new
   * order, so they are checked here, where data from another process comes in.
   *
   * @param event the event to overwrite
   * @throws IllegalArgumentException if the client or symbol of a new order does not exist
   */
  @Override
  public void next(OrderEvent event)
  {
    OrderCodec.readOrder(buffer, offset, event);
    if (event.type == OrderEvent.TYPE_NEW
        && (event.clientId < 0 || event.clientId >= OrderFlow.CLIENTS || event.symbolId < 0
            || event.symbolId >= OrderFlow.SYMBOLS)) {
      throw new IllegalArgumentException(
          "no such client or symbol: " + event.clientId + ", " + event.symbolId);
    }
  }
}
