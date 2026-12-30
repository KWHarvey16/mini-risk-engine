package riskengine;

import com.lmax.disruptor.BlockingWaitStrategy;
import com.lmax.disruptor.BusySpinWaitStrategy;
import com.lmax.disruptor.SleepingWaitStrategy;
import com.lmax.disruptor.WaitStrategy;
import com.lmax.disruptor.YieldingWaitStrategy;
import java.util.Locale;
import java.util.function.Supplier;

/** What a handler thread does while it has no message to handle, from most to least CPU use. */
public enum WaitMode
{

  /** Checks for a message in a loop. Each handler keeps a whole CPU busy. */
  BUSY_SPIN(BusySpinWaitStrategy::new),
  /** Checks 100 times, then offers its CPU to other threads before each check. */
  YIELDING(YieldingWaitStrategy::new),
  /** Checks 100 times, yields 100 times, then sleeps very briefly before each check. */
  SLEEPING(SleepingWaitStrategy::new),
  /** Sleeps until the sender wakes it, which makes sending slower too. */
  BLOCKING(BlockingWaitStrategy::new);

  /** Creates the Disruptor's version of this mode. */
  private final Supplier<WaitStrategy> factory;

  /**
   * Creates a mode.
   *
   * @param factory creates the Disruptor's version of the mode
   */
  WaitMode(Supplier<WaitStrategy> factory)
  {
    this.factory = factory;
  }

  /**
   * Creates a wait strategy for one ring buffer.
   *
   * @return the strategy
   */
  public WaitStrategy newStrategy()
  {
    return factory.get();
  }

  /**
   * Returns the name used in settings and results, such as "busy-spin".
   *
   * @return the name
   */
  public String label()
  {
    return name().toLowerCase(Locale.ROOT).replace('_', '-');
  }

  /**
   * Finds a mode by its label.
   *
   * @param label the label
   * @return the mode
   * @throws IllegalArgumentException if there is no such mode
   */
  public static WaitMode parse(String label)
  {
    for (WaitMode mode : values()) {
      if (mode.label().equals(label)) {
        return mode;
      }
    }
    throw new IllegalArgumentException("unknown wait mode: " + label);
  }
}
