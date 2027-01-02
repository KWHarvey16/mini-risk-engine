package riskengine.aeron;

import io.aeron.Aeron;
import io.aeron.CommonContext;
import io.aeron.ExclusivePublication;
import io.aeron.Image;
import io.aeron.Subscription;
import io.aeron.driver.MediaDriver;
import java.io.BufferedReader;
import java.io.IOException;
import java.lang.ProcessBuilder.Redirect;
import java.lang.management.ManagementFactory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import riskengine.ClientCpus;
import riskengine.CpuLayout;
import riskengine.Generator;
import riskengine.LatencyRecorder;
import riskengine.OrderFlow;
import riskengine.PauseLog;
import riskengine.RunSettings;

/**
 * Measures one round trip run between two processes. This one has the generator, the thread that
 * receives the replies, and Aeron's media driver. It starts an {@link EngineProcess} with the same
 * JVM flags for the rest.
 *
 * <p>Latency runs from a message's intended time to when its reply has been received. Both times
 * are read in this process, so the two processes do not need the same clock.
 */
public final class RoundTripRun
{

  /** Not used: this class has only static methods. */
  private RoundTripRun()
  {
  }

  /**
   * Runs the benchmark once and appends the result to a file.
   *
   * @param args the {@link RunSettings}, whose CPUs are the engine's, then the {@link ClientCpus}
   * @throws IOException if the engine cannot be started or the result cannot be written
   * @throws InterruptedException if the run is interrupted
   * @throws IllegalStateException if either process fails
   */
  public static void main(String[] args) throws IOException, InterruptedException
  {
    RunSettings settings = RunSettings.parse(args);
    ClientCpus cpus = ClientCpus.parse(args[RunSettings.ARGUMENTS]);
    Path enginePauseLog = enginePath(settings.pauseLog());

    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, settings.warmup(),
        settings.messages());
    String aeronDirectory = CommonContext.generateRandomDirName();
    String engineCollections;
    try (MediaDriver driver = AeronLink.startDriver(aeronDirectory)) {
      // Started before this thread is pinned, because on Linux the engine would be pinned too.
      Process engine = startEngine(args, settings.pauseLog(), aeronDirectory);
      try {
        measure(settings, cpus, recorder, aeronDirectory, engine.toHandle());
        engineCollections = awaitEnd(engine);
      }
      finally {
        engine.destroyForcibly().waitFor();
      }
    }

    long now = System.nanoTime();
    long maxPause = Math.max(
        PauseLog.longestPause(settings.pauseLog(), recorder.measuredFrom(), now),
        PauseLog.longestPause(enginePauseLog, recorder.measuredFrom(), now));
    settings.store(recorder, cpus.label() + "/" + settings.cpus().label(), maxPause,
        "generator: " + RunSettings.collections() + "; engine: " + engineCollections);
  }

  /**
   * Sends every message and waits for every reply.
   *
   * @param settings the run's settings
   * @param cpus where this process's threads run
   * @param recorder records each reply
   * @param aeronDirectory the media driver's directory
   * @param engine the engine's process
   * @throws InterruptedException if the run is interrupted
   * @throws IllegalStateException if the engine stops or a reply is missing
   */
  private static void measure(RunSettings settings, ClientCpus cpus, LatencyRecorder recorder,
      String aeronDirectory, ProcessHandle engine) throws InterruptedException
  {
    try (Aeron aeron = AeronLink.connect(aeronDirectory);
        ExclusivePublication orders = AeronLink.sender(aeron, AeronLink.ORDERS);
        Subscription replies = AeronLink.receiver(aeron, AeronLink.REPLIES)) {
      Image image = AeronLink.awaitConnected(aeron, orders, replies, engine);

      CompletableFuture<Void> pinned = new CompletableFuture<>();
      CompletableFuture<Void> received = new CompletableFuture<>();
      Thread receiver = new Thread(() -> {
        try {
          CpuLayout.pinCurrentThread(cpus.receiver());
          pinned.complete(null);
          AeronLink.receive(image, new ReplyReceiver(recorder), settings.totalMessages());
          received.complete(null);
        }
        catch (Throwable exception) {
          pinned.completeExceptionally(exception);
          received.completeExceptionally(exception);
          // The engine cannot send replies any more, so it will stop taking orders. Without this,
          // the generator would wait for it for ever.
          orders.close();
        }
      }, "receiver");
      receiver.setDaemon(true);
      receiver.start();

      try {
        pinned.join();
        CpuLayout.pinCurrentThread(cpus.generator());
        OrderSender sender = new OrderSender(new OrderFlow(RunSettings.SEED), orders);
        new Generator(settings.rate(), System::nanoTime, sender).run(settings.totalMessages());
        received.join();
      }
      catch (CompletionException exception) {
        throw new IllegalStateException("the round trip failed", exception.getCause());
      }
      catch (IllegalStateException exception) {
        // If the receiver failed first, that is the cause, and this is only its effect.
        throw received.isCompletedExceptionally()
            ? new IllegalStateException("the round trip failed", received.exceptionNow())
            : exception;
      }
    }
  }

  /**
   * Starts the engine with this JVM's flags. Its log files get names of their own.
   *
   * @param args this program's arguments
   * @param pauseLog the log of this JVM's pauses
   * @param aeronDirectory the media driver's directory
   * @return the engine's process
   * @throws IOException if it cannot be started
   */
  private static Process startEngine(String[] args, Path pauseLog, String aeronDirectory)
      throws IOException
  {
    List<String> command = new ArrayList<>();
    command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    // The Flight Recorder file, if there is one, has the same name as the log but for the ending.
    String name = baseName(pauseLog);
    for (String flag : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
      command.add(flag.replace(name + ".", baseName(enginePath(pauseLog)) + "."));
    }
    command.addAll(List.of("-cp", System.getProperty("java.class.path"),
        EngineProcess.class.getName()));
    command.addAll(List.of(args).subList(0, RunSettings.ARGUMENTS));
    command.add(aeronDirectory);
    return new ProcessBuilder(command).redirectError(Redirect.INHERIT).start();
  }

  /**
   * Waits for the engine to finish.
   *
   * @param engine the engine's process
   * @return the last line that it printed, which has its garbage collections
   * @throws IOException if its output cannot be read
   * @throws InterruptedException if the thread is interrupted while waiting
   * @throws IllegalStateException if the engine failed
   */
  private static String awaitEnd(Process engine) throws IOException, InterruptedException
  {
    String last = "";
    try (BufferedReader output = engine.inputReader()) {
      for (String line = output.readLine(); line != null; line = output.readLine()) {
        last = line;
      }
    }
    int exitCode = engine.waitFor();
    if (exitCode != 0) {
      throw new IllegalStateException("the engine failed with exit code " + exitCode);
    }
    return last;
  }

  /**
   * Names the engine's version of a log file.
   *
   * @param pauseLog the log of the generator's JVM
   * @return the log of the engine's JVM, in the same folder
   */
  static Path enginePath(Path pauseLog)
  {
    return pauseLog.resolveSibling(baseName(pauseLog) + "_engine.log");
  }

  /**
   * Removes the folder and the ending from a log file's path.
   *
   * @param log the path, which ends in ".log"
   * @return the name without ".log"
   */
  private static String baseName(Path log)
  {
    return log.getFileName().toString().replaceFirst("\\.log$", "");
  }
}
