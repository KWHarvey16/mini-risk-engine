package riskengine;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests how the pinning and waiting settings are read. */
class CpuLayoutTest
{

  /** The four CPUs are read in the order that a message meets the threads. */
  @Test
  void readsFourCpus()
  {
    CpuLayout layout = CpuLayout.parse("0+2+14+6");

    assertEquals(new CpuLayout(0, 2, 14, 6), layout);
    assertEquals("0+2+14+6", layout.label());
  }

  /** "none" means that no thread is pinned. */
  @Test
  void readsNone()
  {
    assertEquals(CpuLayout.UNPINNED, CpuLayout.parse("none"));
    assertEquals("none", CpuLayout.UNPINNED.label());
  }

  /** Too few or too many CPUs, a repeated CPU and other text are refused. */
  @ParameterizedTest
  @ValueSource(strings = { "", "0", "0+1+2", "0+1+2+3+4", "0+1+2+2", "0+1+2+-1", "0-3", "a+b+c+d" })
  void refusesOtherText(String label)
  {
    assertThrows(IllegalArgumentException.class, () -> CpuLayout.parse(label));
  }

  /** Every wait mode can be found by its label. */
  @ParameterizedTest
  @EnumSource
  void waitModeCanBeFoundByItsLabel(WaitMode mode)
  {
    assertEquals(mode, WaitMode.parse(mode.label()));
  }

  /** An unknown wait mode is refused. */
  @Test
  void refusesAnUnknownWaitMode()
  {
    assertThrows(IllegalArgumentException.class, () -> WaitMode.parse("spin"));
  }
}
