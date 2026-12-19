package io.vanillabp.integration.test.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * What the check of the configuration types reports, and what it leaves alone.
 * <p>
 * The classes below live in a package which starts with <code>io.vanillabp.</code>, so the
 * check treats them like the configuration of an adapter.
 */
@ExtendWith(SuppressOutputExtension.class)
public class ConfigurationSectionsTest {

  /** A single value the way it has to be: an enum. */
  public enum Mode {
    FAST,
    SAFE
  }

  /** A single value which breaks the rule: a class of VanillaBP built from one string. */
  public static final class Timeout {

    private final String value;

    /**
     * @param value What the user wrote
     */
    public Timeout(
        final String value) {

      this.value = value;

    }

    @Override
    public String toString() {

      return value;

    }

  }

  /** A single value which breaks the rule: a class of VanillaBP made by a static factory. */
  public static final class Code {

    private Code() {
    }

    /**
     * @param text What the user wrote
     * @return The code
     */
    public static Code of(
        final String text) {

      return new Code();

    }

  }

  /** A section which follows the rule, written as a record. */
  public record Worker(Duration timeout, Mode mode) {
  }

  /** A section which follows the rule. */
  public static class Workflow {

    private Mode mode;

    private Worker worker;

    /**
     * @param mode The mode
     */
    public void setMode(
        final Mode mode) {

      this.mode = mode;

    }

    /**
     * @param worker The worker
     */
    public void setWorker(
        final Worker worker) {

      this.worker = worker;

    }

  }

  /** The class an adapter binds below <code>vanillabp</code>, with every shape at once. */
  public static class GoodProperties {

    /**
     * @param workflows The workflows by id
     */
    public void setWorkflows(
        final Map<String, Workflow> workflows) {
    }

    /**
     * @param interval A JDK type, which is a single value on purpose
     */
    public void setInterval(
        final Duration interval) {
    }

    /**
     * @param modes A list of enums
     */
    public void setModes(
        final List<Mode> modes) {
    }

  }

  /** The same, with two single values of VanillaBP hidden below a map and a list. */
  public static class BadProperties extends GoodProperties {

    /**
     * @param timeouts A single value of VanillaBP per id
     */
    public void setTimeouts(
        final Map<String, Timeout> timeouts) {
    }

    /**
     * @param codes Single values of VanillaBP
     */
    public void setCodes(
        final List<Code> codes) {
    }

  }

  @Test
  @DisplayName("A class of VanillaBP which is bound as a single value is reported")
  public void aSingleValueOfVanillaBpIsReported() {

    final var found = ConfigurationSections.singleValuesOfVanillaBp(BadProperties.class);

    assertEquals(2, found.size(), found.toString());
    final var description = ConfigurationSections.describeSingleValues(found);
    assertTrue(description.contains("BadProperties.timeouts[*]: "
        + Timeout.class.getName()), description);
    assertTrue(description.contains("BadProperties.codes[*]: "
        + Code.class.getName()), description);
    assertTrue(description.contains("Use a JDK type or an enum for a single value."), description);

  }

  @Test
  @DisplayName("Enums, JDK types, records and classes with setters pass")
  public void sectionsAndAllowedValuesPass() {

    final var found = ConfigurationSections.singleValuesOfVanillaBp(GoodProperties.class);

    assertTrue(found.isEmpty(), ConfigurationSections.describeSingleValues(found));

  }

  @Test
  @DisplayName("The walk goes through maps into sections and into records")
  public void theWalkReachesTheNestedSections() {

    final var sections = ConfigurationSections.sectionsOf(GoodProperties.class);

    assertTrue(sections.contains(Workflow.class), sections.toString());
    assertTrue(sections.contains(Worker.class), sections.toString());

  }

  @Test
  @DisplayName("A class of VanillaBP without anything to bind below it is reported")
  public void aTypeWithoutPropertiesIsReported() {

    final var found = ConfigurationSections.singleValuesOfVanillaBp(WithAnEmptyType.class);

    assertEquals(1, found.size(), found.toString());
    assertTrue(found.getFirst().reason().contains("no setter and is no record"), found.toString());

  }

  /** A type of VanillaBP which has nothing a binder could write into. */
  public static final class Nothing {
  }

  /** A configuration class which names it. */
  public static class WithAnEmptyType {

    /**
     * @param nothing A type with nothing to bind
     */
    public void setNothing(
        final Nothing nothing) {
    }

  }

}
