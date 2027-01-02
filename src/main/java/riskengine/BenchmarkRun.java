package riskengine;

import java.io.IOException;

/** Measures one run in this JVM. {@link BenchmarkSuite} starts a new JVM for each run. */
public final class BenchmarkRun
{

  /** Not used: this class has only static methods. */
  private BenchmarkRun()
  {
  }

  /**
   * Runs the benchmark once and appends the result to a file.
   *
   * @param args the {@link RunSettings}
   * @throws IOException if the journal cannot be created or the result cannot be written
   * @throws InterruptedException if the run is interrupted
   */
  public static void main(String[] args) throws IOException, InterruptedException
  {
    RunSettings settings = RunSettings.parse(args);
    CpuLayout cpus = settings.cpus();

    LatencyRecorder recorder = new LatencyRecorder(System::nanoTime, settings.warmup(),
        settings.messages());
    RiskHandler riskHandler = RunSettings.createRiskHandler();
    try (Journal journal = settings.createJournal();
        Pipeline pipeline = new Pipeline(new OrderFlow(RunSettings.SEED), journal, riskHandler,
            recorder, settings.waitMode(), cpus)) {
      // This thread sends the messages. It is pinned last, because on Linux the threads that a
      // pinned thread starts are pinned too.
      CpuLayout.pinCurrentThread(cpus.generator());
      new Generator(settings.rate(), System::nanoTime, pipeline::send)
          .run(settings.totalMessages());
      pipeline.awaitLast();
    }

    long maxPause = PauseLog.longestPause(settings.pauseLog(), recorder.measuredFrom(),
        System.nanoTime());
    settings.store(recorder, cpus.label(), maxPause, RunSettings.collections());
  }
}
