package riskengine;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Tests how the CPUs of the generator's process are read and checked. */
class ClientCpusTest
{

  /** A label gives the CPUs that it names, and the CPUs give the same label. */
  @Test
  void labelCanBeReadBack()
  {
    assertEquals(new ClientCpus(0, 11), ClientCpus.parse("0+11"));
    assertEquals("0+11", ClientCpus.parse("0+11").label());
    assertEquals(ClientCpus.UNPINNED, ClientCpus.parse("none"));
    assertEquals("none", ClientCpus.UNPINNED.label());
  }

  /** A wrong label is reported. */
  @ParameterizedTest
  @ValueSource(strings = { "", "1", "1+1", "0+1+2", "0,1", "-1+0" })
  void rejectsAWrongLabel(String label)
  {
    assertThrows(IllegalArgumentException.class, () -> ClientCpus.parse(label));
  }

  /** No CPU may be used in both processes. */
  @Test
  void rejectsACpuThatTheEngineUses()
  {
    CpuLayout engine = CpuLayout.parse("2+3+4+5");

    assertThrows(IllegalArgumentException.class,
        () -> ClientCpus.parse("0+5").requireSeparateFrom(engine));
    assertThrows(IllegalArgumentException.class,
        () -> ClientCpus.parse("2+0").requireSeparateFrom(engine));
    assertDoesNotThrow(() -> ClientCpus.parse("0+1").requireSeparateFrom(engine));
    assertDoesNotThrow(() -> ClientCpus.UNPINNED.requireSeparateFrom(CpuLayout.UNPINNED));
  }
}
