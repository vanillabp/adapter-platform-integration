package io.vanillabp.integration.test.utils.startup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.startup.StartupFindingsReader.StartupFinding;

/**
 * The reader against classes of the same shape as the platform's. This module cannot see the
 * platform's classes, see the javadoc of {@link StartupFindingsReader}. The tests of
 * {@code migration-adapter/runtime} read the real ones through this reader, so a change of
 * their shape fails there.
 */
@ExtendWith(SuppressOutputExtension.class)
public class StartupFindingsReaderTest {

  /** Stands in for {@code StartupFindings.Severity}. */
  public enum Severity {
    NOTICE,
    WARNING
  }

  /** Stands in for {@code StartupTopic}. */
  public enum Topic {
    CONFIGURATION,
    PROCESSES
  }

  /** Stands in for {@code StartupFindings.Finding}. */
  public record Finding(Severity severity, Topic topic, String scope, String message) {
  }

  /** Stands in for {@code StartupFindings}. */
  public static class Findings {

    private final List<Finding> findings;

    /**
     * @param findings What the start found
     */
    public Findings(
        final List<Finding> findings) {

      this.findings = findings;

    }

    /**
     * @return What the start found
     */
    public List<Finding> findings() {

      return findings;

    }

  }

  /** Stands in for {@code MigrationAdapterProperties}. */
  public static class Properties {

    private final Findings startupFindings;

    /**
     * @param startupFindings What the start found
     */
    public Properties(
        final Findings startupFindings) {

      this.startupFindings = startupFindings;

    }

    /**
     * @return What the start found
     */
    public Findings startupFindings() {

      return startupFindings;

    }

  }

  private static final Findings TWO_FINDINGS_ABOUT_ONE_ADAPTER = new Findings(
      List
          .of(
              new Finding(Severity.WARNING, Topic.CONFIGURATION, "adapter 'c7own'", "The delivery log is missing."),
              new Finding(Severity.NOTICE, Topic.PROCESSES, "adapter 'c7own'", "Nothing to deploy."),
              new Finding(Severity.NOTICE, Topic.CONFIGURATION, null, "Says something about everything.")));

  @Test
  @DisplayName("Each finding comes back as one entry with its severity, topic, scope and message")
  public void eachFindingIsOneEntry() {

    final var findings = StartupFindingsReader.findingsOf(TWO_FINDINGS_ABOUT_ONE_ADAPTER);

    assertEquals(
        List
            .of(
                new StartupFinding(
                    Severity.WARNING, Topic.CONFIGURATION, "adapter 'c7own'", "The delivery log is missing."),
                new StartupFinding(Severity.NOTICE, Topic.PROCESSES, "adapter 'c7own'", "Nothing to deploy."),
                new StartupFinding(Severity.NOTICE, Topic.CONFIGURATION, null, "Says something about everything.")),
        findings);
    assertSame(Severity.WARNING, findings.getFirst().severity(), "a test compares the constant itself");

  }

  @Test
  @DisplayName("The scope of one finding and the message of another do not make a match")
  public void twoHalvesOfTwoFindingsDoNotMatch() {

    final var findings = StartupFindingsReader.findingsOf(TWO_FINDINGS_ABOUT_ONE_ADAPTER);

    assertTrue(
        findings
            .stream()
            .noneMatch(
                finding -> "adapter 'c7own'".equals(finding.scope()) && finding.message().contains("everything")),
        "the scope comes from one finding, the message from another");

  }

  @Test
  @DisplayName("The properties which hold the findings are read the same way")
  public void thePropertiesAreReadTheSameWay() {

    assertEquals(
        StartupFindingsReader.findingsOf(TWO_FINDINGS_ABOUT_ONE_ADAPTER),
        StartupFindingsReader.findingsOf(new Properties(TWO_FINDINGS_ABOUT_ONE_ADAPTER)));

  }

  @Test
  @DisplayName("An entry puts the scope in front of the message, where there is one")
  public void anEntryPutsTheScopeInFront() {

    final var findings = StartupFindingsReader.findingsOf(TWO_FINDINGS_ABOUT_ONE_ADAPTER);

    assertEquals("adapter 'c7own': Nothing to deploy.", findings.get(1).entry());
    assertEquals("Says something about everything.", findings.get(2).entry());

  }

  @Test
  @DisplayName("An object which holds no findings is refused with a message which says what to pass")
  public void anObjectWithoutFindingsIsRefused() {

    final var refused = assertThrows(
        IllegalArgumentException.class,
        () -> StartupFindingsReader.findingsOf("not the findings"));

    assertTrue(
        refused.getMessage().contains("MigrationAdapterProperties"),
        () -> "the message has to say what to pass instead, but it is: "
            + refused.getMessage());
    assertThrows(IllegalArgumentException.class, () -> StartupFindingsReader.findingsOf(null));

  }

  @Test
  @DisplayName("A finding of another shape names what is missing")
  public void aFindingOfAnotherShapeNamesWhatIsMissing() {

    final var findings = new Object() {

      @SuppressWarnings("unused")
      public List<Object> findings() {

        return List.of("a finding without accessors");

      }

    };

    final var changed = assertThrows(
        IllegalStateException.class,
        () -> StartupFindingsReader.findingsOf(findings));

    assertTrue(
        changed.getMessage().contains("severity()"),
        () -> "the message has to name the accessor which is gone, but it is: "
            + changed.getMessage());

  }

}
