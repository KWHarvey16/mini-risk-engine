package riskengine.aeron;

import io.aeron.Aeron;
import io.aeron.ExclusivePublication;
import io.aeron.Image;
import io.aeron.Subscription;
import java.io.IOException;
import riskengine.CpuLayout;
import riskengine.Journal;
import riskengine.Pipeline;
import riskengine.RunSettings;

/**
 * The engine on its own, for the round trip between two processes. It receives orders over Aeron,
 * passes them through the same {@link Pipeline} as a run in one process, and sends each result
 * back. {@link RoundTripRun} starts it and has the generator.
 */
public final class EngineProcess
{

  /** Not used: this class has only static methods. */
  private EngineProcess()
  {
  }

  /**
   * Handles one run's messages, then prints this JVM's garbage collections as its last line.
   *
   * @param args the {@link RunSettings}, then the media driver's directory
   * @throws IOException if the journal cannot be created
   * @throws InterruptedException if the run is interrupted
   */
  public static void main(String[] args) throws IOException, InterruptedException
  {
    RunSettings settings = RunSettings.parse(args);
    String aeronDirectory = args[RunSettings.ARGUMENTS];
    ProcessHandle client = ProcessHandle.current().parent().orElseThrow();
    CpuLayout cpus = settings.cpus();

    OrderReceiver receiver = new OrderReceiver();
    // The journal comes first because creating it can take many seconds, and a media driver gives
    // up on a process that is connected but silent.
    try (Journal journal = settings.createJournal();
        Aeron aeron = AeronLink.connect(aeronDirectory);
        ExclusivePublication replies = AeronLink.sender(aeron, AeronLink.REPLIES);
        Pipeline pipeline = new Pipeline(receiver, journal, RunSettings.createRiskHandler(),
            new ReplySender(replies, settings.totalMessages()), settings.waitMode(), cpus);
        Subscription orders = AeronLink.receiver(aeron, AeronLink.ORDERS)) {
      receiver.connect(pipeline);
      Image image = AeronLink.awaitConnected(aeron, replies, orders, client);
      // This thread receives the orders. It is pinned last, like the generator in BenchmarkRun.
      CpuLayout.pinCurrentThread(cpus.generator());
      AeronLink.receive(image, receiver, settings.totalMessages());
      pipeline.awaitLast();
    }
    System.out.println(RunSettings.collections());
  }
}
