package riskengine;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

/**
 * Pins threads to CPUs by calling the operating system, because Java has no method for it. Works on
 * 64-bit Linux and Windows. Pinning stops the thread from moving, but does not keep other threads
 * off its CPU.
 */
public final class CpuPinning
{

  /** CPUs in Linux's standard CPU set. */
  private static final int LINUX_CPUS = 1024;

  /** CPUs in Windows' thread affinity mask. */
  private static final int WINDOWS_CPUS = 64;

  /** Not used: this class has only static methods. */
  private CpuPinning()
  {
  }

  /**
   * Allows the calling thread to run only on one CPU. On Linux, threads that it starts later are
   * pinned to the same CPU, so start other threads first.
   *
   * @param cpu the logical CPU, starting at 0
   * @throws IllegalStateException if the operating system refuses, for example because there is no
   *         such CPU
   * @throws UnsupportedOperationException if this operating system is not supported
   */
  public static void pinCurrentThread(int cpu)
  {
    String os = System.getProperty("os.name");
    boolean pinned;
    try {
      if (os.equals("Linux")) {
        pinned = pinOnLinux(cpu);
      }
      else if (os.startsWith("Windows")) {
        pinned = pinOnWindows(cpu);
      }
      else {
        throw new UnsupportedOperationException("cannot pin threads on " + os);
      }
    }
    catch (RuntimeException | Error exception) {
      throw exception;
    }
    catch (Throwable exception) {
      // A method handle declares Throwable, but these C functions throw nothing.
      throw new IllegalStateException(exception);
    }
    if (!pinned) {
      throw new IllegalStateException("cannot pin a thread to CPU " + cpu);
    }
  }

  /**
   * Calls {@code sched_setaffinity}.
   *
   * @param cpu the CPU
   * @return whether it worked
   * @throws Throwable never in practice; a method handle declares it
   */
  private static boolean pinOnLinux(int cpu) throws Throwable
  {
    if (cpu < 0 || cpu >= LINUX_CPUS) {
      return false;
    }
    Linker linker = Linker.nativeLinker();
    MethodHandle setAffinity = linker.downcallHandle(
        linker.defaultLookup().find("sched_setaffinity").orElseThrow(),
        FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_LONG,
            ValueLayout.ADDRESS));
    try (Arena arena = Arena.ofConfined()) {
      // One bit per CPU, in 64-bit words.
      MemorySegment mask = arena.allocate(ValueLayout.JAVA_LONG, LINUX_CPUS / Long.SIZE);
      mask.setAtIndex(ValueLayout.JAVA_LONG, cpu / Long.SIZE, 1L << (cpu % Long.SIZE));
      int currentThread = 0;
      return (int) setAffinity.invokeExact(currentThread, mask.byteSize(), mask) == 0;
    }
  }

  /**
   * Calls {@code SetThreadAffinityMask}.
   *
   * @param cpu the CPU
   * @return whether it worked
   * @throws Throwable never in practice; a method handle declares it
   */
  private static boolean pinOnWindows(int cpu) throws Throwable
  {
    if (cpu < 0 || cpu >= WINDOWS_CPUS) {
      return false;
    }
    Linker linker = Linker.nativeLinker();
    SymbolLookup kernel = SymbolLookup.libraryLookup("kernel32", Arena.global());
    MethodHandle currentThread = linker.downcallHandle(
        kernel.find("GetCurrentThread").orElseThrow(), FunctionDescriptor.of(ValueLayout.ADDRESS));
    MethodHandle setAffinity = linker.downcallHandle(
        kernel.find("SetThreadAffinityMask").orElseThrow(), FunctionDescriptor
            .of(ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_LONG));
    // Returns the thread's previous mask, or zero if it fails.
    return (long) setAffinity.invokeExact((MemorySegment) currentThread.invokeExact(),
        1L << cpu) != 0;
  }
}
