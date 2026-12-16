package io.vanillabp.integration.test.utils.startup;

import java.lang.reflect.InvocationTargetException;
import java.util.List;

/**
 * Reads what VanillaBP found while an application started, one entry per finding.
 * <p>
 * At the end of a start VanillaBP writes its findings as one block. Each finding there has a
 * line which says what it is about (a workflow module, a BPMN process, an adapter id) and a
 * sentence below it. A test which reads the whole block as one string and asserts both halves
 * on their own can be fooled. The two halves may come from two different findings. Many
 * findings name the same adapter id, for example. So a test asks this class for the findings
 * and asserts the scope and the message of ONE of them:
 *
 * <pre>{@code
 * final var findings = StartupFindingsReader.findingsOf(
 *     application.getBean(MigrationAdapterProperties.class));
 * assertTrue(findings
 *     .stream()
 *     .anyMatch(finding -> (finding.scope() != null)
 *         && finding.scope().contains("adapter 'c7own'")
 *         && finding.message().contains(MISSING_DELIVERY_LOG)),
 *     findings::toString);
 * }</pre>
 *
 * The findings are read from the running application, not from the output. The format of the
 * block may change, and a test should not break when it does. So the test has to read them
 * while the application is still open. A finding which arrives after the block was written is
 * not in the block either, and this class does not return it.
 * <p>
 * The findings live in {@code migration-adapter/runtime}, whose tests use this module. A
 * dependency on that module would be a cycle, and Maven refuses cycles. So this class reads
 * them by reflection, and the severity and the topic come back as the enum constants of the
 * platform. A test compares them with {@code ==} to {@code StartupFindings.Severity} and
 * {@code StartupTopic}, which are on its own classpath.
 */
public final class StartupFindingsReader {

  /**
   * One finding, as VanillaBP collected it.
   *
   * @param severity How loud it is, a constant of {@code StartupFindings.Severity}
   * @param topic Where its fix lies, a constant of {@code StartupTopic}
   * @param scope What it is about, for example {@code adapter 'c7own'} or
   *        {@code workflow module 'orders', adapter 'c7own'}, or {@code null} where it is about
   *        the whole application
   * @param message The sentence a developer reads, ending with what to do
   */
  public record StartupFinding(
                               Enum<?> severity,
                               Enum<?> topic,
                               String scope,
                               String message) {

    /**
     * The finding as one line of text: the scope, a colon and the message. This is the form
     * in which VanillaBP logs a finding which arrives too late for the block. A test which
     * looks for a phrase that spans both halves reads this, and it still reads one finding.
     *
     * @return The scope and the message, or the message alone where there is no scope
     */
    public String entry() {

      return scope == null
          ? message
          : scope
              + ": "
              + message;

    }

  }

  private StartupFindingsReader() {
  }

  /**
   * Reads the findings of one start, in the order they were found.
   *
   * @param startupFindingsOrProperties The {@code StartupFindings} of the application, or the
   *        {@code MigrationAdapterProperties} which hold them
   * @return One entry per finding, a copy
   * @throws IllegalArgumentException if the object is neither of the two
   * @throws IllegalStateException if the platform changed the shape this class reads. The
   *         message says what is gone.
   */
  public static List<StartupFinding> findingsOf(
      final Object startupFindingsOrProperties) {

    if (startupFindingsOrProperties == null) {
      throw new IllegalArgumentException("There are no startup findings to read, the object is null");
    }
    final var startupFindings = hasMethod(startupFindingsOrProperties, "startupFindings")
        ? call(startupFindingsOrProperties, "startupFindings")
        : startupFindingsOrProperties;
    if (!hasMethod(startupFindings, "findings")) {
      throw new IllegalArgumentException(
          """
              '%s' holds no startup findings. Pass the StartupFindings of the application, or \
              its MigrationAdapterProperties."""
              .formatted(startupFindingsOrProperties.getClass().getName()));
    }
    final var findings = (List<?>) call(startupFindings, "findings");
    return findings
        .stream()
        .map(finding -> new StartupFinding(
            (Enum<?>) call(finding, "severity"), (Enum<?>) call(finding, "topic"), (String) call(finding,
                "scope"), (String) call(finding, "message")))
        .toList();

  }

  private static boolean hasMethod(
      final Object target,
      final String name) {

    try {
      target.getClass().getMethod(name);
      return true;
    } catch (final NoSuchMethodException missing) {
      return false;
    }

  }

  private static Object call(
      final Object target,
      final String name) {

    try {
      return target
          .getClass()
          .getMethod(name)
          .invoke(target);
    } catch (final NoSuchMethodException | IllegalAccessException gone) {
      throw new IllegalStateException(
          """
              '%s' does not offer '%s()' any more! StartupFindingsReader reads it by name, so \
              follow the change there."""
              .formatted(target.getClass().getName(), name), gone);
    } catch (final InvocationTargetException failed) {
      throw new IllegalStateException(
          "'%s()' of '%s' failed".formatted(name, target.getClass().getName()), failed.getCause());
    }

  }

}
