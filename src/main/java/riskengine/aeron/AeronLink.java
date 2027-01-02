package riskengine.aeron;

import io.aeron.Aeron;
import io.aeron.CommonContext;
import io.aeron.ExclusivePublication;
import io.aeron.Image;
import io.aeron.Publication;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import io.aeron.driver.ThreadingMode;
import io.aeron.logbuffer.BufferClaim;
import io.aeron.logbuffer.FragmentHandler;
import io.aeron.logbuffer.Header;
import org.agrona.DirectBuffer;

/**
 * What the two processes share to talk over Aeron. Orders and replies each have their own stream in
 * shared memory (Aeron's IPC), so no message goes through the operating system or a network.
 *
 * <p>Aeron's media driver sets up the shared memory and limits how far a sender can get ahead. It
 * is not in the path of a message. It runs on one thread that sleeps when there is nothing to do.
 */
final class AeronLink
{

  /** Shared memory on this machine. */
  private static final String CHANNEL = CommonContext.IPC_CHANNEL;
  /** The stream of orders, from the generator's process to the engine's. */
  static final int ORDERS = 1;
  /** The stream of replies, from the engine's process to the generator's. */
  static final int REPLIES = 2;

  /**
   * Bytes in each of a stream's three buffers. A sender can be half of this ahead of the receiver,
   * which is about 87,000 orders.
   */
  private static final int TERM_LENGTH = 16 * 1024 * 1024;

  /** Most messages to handle before checking again for a problem. */
  private static final int POLL_LIMIT = 64;

  /** Not used: this class has only static methods. */
  private AeronLink()
  {
  }

  /**
   * Starts a media driver in this process. Its files are deleted when it is closed.
   *
   * @param directory the directory for the shared memory, which both processes need to know
   * @return the driver
   */
  static MediaDriver startDriver(String directory)
  {
    return MediaDriver.launch(new MediaDriver.Context().aeronDirectoryName(directory)
        .threadingMode(ThreadingMode.SHARED).ipcTermBufferLength(TERM_LENGTH)
        .termBufferSparseFile(false).dirDeleteOnStart(true).dirDeleteOnShutdown(true));
  }

  /**
   * Connects to the media driver. The shared memory is touched in advance, so that the first
   * messages do not wait for the operating system to provide it.
   *
   * @param directory the driver's directory
   * @return the connection
   */
  static Aeron connect(String directory)
  {
    return Aeron
        .connect(new Aeron.Context().aeronDirectoryName(directory).preTouchMappedMemory(true));
  }

  /**
   * Opens a stream for sending. Only one thread may use it.
   *
   * @param aeron the connection
   * @param stream {@link #ORDERS} or {@link #REPLIES}
   * @return the sending side
   */
  static ExclusivePublication sender(Aeron aeron, int stream)
  {
    return aeron.addExclusivePublication(CHANNEL, stream);
  }

  /**
   * Opens a stream for receiving.
   *
   * @param aeron the connection
   * @param stream {@link #ORDERS} or {@link #REPLIES}
   * @return the receiving side
   */
  static Subscription receiver(Aeron aeron, int stream)
  {
    return aeron.addSubscription(CHANNEL, stream);
  }

  /**
   * Waits until the other process can receive what this one sends, and the other way round.
   *
   * @param aeron the connection
   * @param sender this process's sending side
   * @param receiver this process's receiving side
   * @param other the other process
   * @return the messages from the other process
   * @throws InterruptedException if the thread is interrupted while waiting
   * @throws IllegalStateException if the other process or the media driver has stopped
   */
  static Image awaitConnected(Aeron aeron, ExclusivePublication sender, Subscription receiver,
      ProcessHandle other) throws InterruptedException
  {
    while (!sender.isConnected() || receiver.imageCount() == 0) {
      if (aeron.isClosed() || !other.isAlive()) {
        throw new IllegalStateException("the other process stopped before it was connected");
      }
      Thread.sleep(1);
    }
    return receiver.imageAtIndex(0);
  }

  /**
   * Reserves space for one message in the shared memory. Waits while the other process is too far
   * behind, which makes later messages late.
   *
   * @param sender the sending side
   * @param length bytes in the message
   * @param claim where to write the message; the caller commits it
   * @throws IllegalStateException if the other process has gone
   */
  static void claim(ExclusivePublication sender, int length, BufferClaim claim)
  {
    long position = sender.tryClaim(length, claim);
    while (position < 0) {
      if (position != Publication.BACK_PRESSURED && position != Publication.ADMIN_ACTION) {
        throw new IllegalStateException(
            "cannot send to the other process: " + Publication.errorString(position));
      }
      Thread.onSpinWait();
      position = sender.tryClaim(length, claim);
    }
  }

  /**
   * Handles messages until enough have arrived. Busy-spins while there are none.
   *
   * @param image the messages from the other process
   * @param handler receives each message; create it in advance, as it is used for all of them
   * @param count how many messages to handle
   * @throws IllegalStateException if the other process has gone, or the handler threw an exception
   */
  static void receive(Image image, FragmentHandler handler, long count)
  {
    FailureKeeper keeper = new FailureKeeper(handler);
    long received = 0;
    while (received < count) {
      int polled = image.poll(keeper, (int) Math.min(POLL_LIMIT, count - received));
      received += polled;
      if (keeper.failure != null) {
        throw new IllegalStateException("cannot handle a message", keeper.failure);
      }
      if (polled == 0) {
        if (image.isClosed()) {
          throw new IllegalStateException(
              "the other process stopped after " + received + " of " + count + " messages");
        }
        Thread.onSpinWait();
      }
    }
  }

  /**
   * Keeps the first exception from a handler. Aeron would only print it and go on to the next
   * message, and the run would give a result although a message was not handled.
   */
  private static final class FailureKeeper implements FragmentHandler
  {

    /** Handles the messages until it fails. */
    private final FragmentHandler handler;

    /** The first exception, or null. */
    private RuntimeException failure;

    /**
     * Creates a keeper.
     *
     * @param handler handles the messages
     */
    FailureKeeper(FragmentHandler handler)
    {
      this.handler = handler;
    }

    @Override
    public void onFragment(DirectBuffer buffer, int offset, int length, Header header)
    {
      if (failure != null) {
        return;
      }
      try {
        handler.onFragment(buffer, offset, length, header);
      }
      catch (RuntimeException exception) {
        failure = exception;
      }
    }
  }
}
