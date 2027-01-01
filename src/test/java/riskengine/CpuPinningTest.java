package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.junit.jupiter.api.Timeout.ThreadMode.SEPARATE_THREAD;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Tests pinning on the real operating system. Each test has its own thread, which ends with it. */
@Timeout(value = 30, threadMode = SEPARATE_THREAD)
class CpuPinningTest
{

  /** Skips the tests where pinning is not supported or there is only one CPU. */
  @BeforeEach
  void needsSupportedMachine()
  {
    assumeTrue(isSupported() && Runtime.getRuntime().availableProcessors() > 1);
  }

  /** After pinning, the thread runs on the chosen CPU, and can be moved to another one. */
  @Test
  void threadRunsOnTheChosenCpu()
  {
    for (int cpu : new int[] { 0, 1, 0 }) {
      CpuPinning.pinCurrentThread(cpu);
      for (int i = 0; i < 1_000; i++) {
        assertEquals(cpu, currentCpu());
        Thread.yield();
      }
    }
  }

  /** A CPU that cannot exist is reported, not ignored. */
  @Test
  void refusesACpuThatDoesNotExist()
  {
    assertThrows(IllegalStateException.class, () -> CpuPinning.pinCurrentThread(-1));
    assertThrows(IllegalStateException.class, () -> CpuPinning.pinCurrentThread(100_000));
  }

  /** Returns whether threads can be pinned on this operating system. */
  static boolean isSupported()
  {
    String os = System.getProperty("os.name");
    return os.equals("Linux") || os.startsWith("Windows");
  }

  /** Asks the operating system which CPU the calling thread is on. */
  static int currentCpu()
  {
    Linker linker = Linker.nativeLinker();
    boolean linux = System.getProperty("os.name").equals("Linux");
    SymbolLookup lookup = linux ? linker.defaultLookup()
        : SymbolLookup.libraryLookup("kernel32", Arena.global());
    String function = linux ? "sched_getcpu" : "GetCurrentProcessorNumber";
    try {
      return (int) linker.downcallHandle(lookup.find(function).orElseThrow(),
          FunctionDescriptor.of(ValueLayout.JAVA_INT)).invokeExact();
    }
    catch (Throwable exception) {
      throw new AssertionError(exception);
    }
  }
}
