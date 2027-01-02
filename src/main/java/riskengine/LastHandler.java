package riskengine;

import com.lmax.disruptor.EventHandler;

/** The last handler of a {@link Pipeline}, which knows when the run is complete. */
public interface LastHandler extends EventHandler<OrderEvent>
{

  /**
   * Waits for the last message to be handled.
   *
   * @param timeoutMillis how long to wait
   * @return whether the last message has been handled
   * @throws InterruptedException if the thread is interrupted while waiting
   */
  boolean awaitLast(long timeoutMillis) throws InterruptedException;
}
