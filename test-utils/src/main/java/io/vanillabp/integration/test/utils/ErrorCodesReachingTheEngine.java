package io.vanillabp.integration.test.utils;

import java.nio.file.Path;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import io.vanillabp.integration.test.utils.IdentifiersReachingTheEngine.EngineCommand;

/**
 * Reads the main sources of a repository and finds every place where a BPMN error code is
 * handed to the engine. So the build of an adapter can require that each of them scopes the
 * code first.
 * <p>
 * Under the name-clash-avoidance mode <code>use-prefix</code>, the <code>errorCode</code> of a
 * <code>bpmn:error</code> is deployed with the workflow module in front of it, like every other
 * identifier of that module. No boundary event of the deployed model catches a code sent
 * unscoped, and nothing says so. The engine takes the command, and the workflow walks past the
 * error path.
 * <p>
 * This is {@link IdentifiersReachingTheEngine} for BPMN error codes alone. That class reads
 * message names, signal names and escalation codes as well, by the same rule. An adapter which
 * checks more than error codes uses it instead of this one. Each adapter names its commands as
 * {@link ErrorCommand}s. A caller in the coverage gate of an adapter looks like this:
 *
 * <pre>{@code
 * private static final List<ErrorCommand> COMMANDS = List.of(
 *     new ErrorCommand(Pattern.compile("new\\s+BpmnError\\s*\\("), 0));
 *
 * final var offenders = ErrorCodesReachingTheEngine.unscopedErrorCodes(root, COMMANDS);
 * assertTrue(offenders.isEmpty(), () -> ErrorCodesReachingTheEngine.describeUnscopedErrorCodes(offenders));
 * assertTrue(ErrorCodesReachingTheEngine.callSites(root, COMMANDS) > 0);
 * }</pre>
 *
 * The second assertion matters. A scan which finds nothing passes every rule, for example after
 * a command was renamed.
 */
public final class ErrorCodesReachingTheEngine {

  /**
   * One way in which an adapter hands a BPMN error code to the engine.
   *
   * @param opening The regular expression for what starts such a call in the source, up to and
   *        including the opening bracket of its argument list. For example
   *        <code>new\s+BpmnError\s*\(</code> for a constructor, or
   *        <code>\.errorCode\s*\(</code> for a method of a command builder.
   * @param errorCodeArgument Which argument of that list is the error code, counted from zero
   */
  public record ErrorCommand(Pattern opening, int errorCodeArgument) {

    /**
     * Checks the two values at once, so a wrong caller fails before it reads a file.
     *
     * @param opening What starts such a call, up to and including the opening bracket
     * @param errorCodeArgument Which argument is the error code, counted from zero
     */
    public ErrorCommand {

      if (opening == null) {
        throw new IllegalArgumentException("An error command needs the pattern of its opening");
      }
      if (errorCodeArgument < 0) {
        throw new IllegalArgumentException(
            "The error code is argument %d of '%s', but arguments are counted from zero"
                .formatted(errorCodeArgument, opening));
      }

    }

    /**
     * The same command for the check which reads every kind of identifier.
     *
     * @return The same command in the form {@link IdentifiersReachingTheEngine} reads
     */
    public EngineCommand toEngineCommand() {

      return EngineCommand.errorCode(opening, errorCodeArgument);

    }

  }

  /**
   * One place where an error code reaches the engine without being scoped.
   *
   * @param file The source file, relative to the repository root
   * @param line The line the command is built on, so a failing build can be opened there
   * @param expression The error-code argument as it stands in the source
   */
  public record UnscopedErrorCode(Path file, int line, String expression) {
  }

  private ErrorCodesReachingTheEngine() {
  }

  /**
   * How many places of a repository hand an error code to the engine, scoped or not. A check
   * asserts that this is not zero. A scan which finds nothing passes every rule.
   *
   * @param repositoryRoot The repository's root directory
   * @param commands The ways in which the adapter hands an error code to the engine
   * @return The number of call sites found
   */
  public static int callSites(
      final Path repositoryRoot,
      final Collection<ErrorCommand> commands) {

    return IdentifiersReachingTheEngine
        .callSites(repositoryRoot, engineCommands(commands))
        .values()
        .stream()
        .mapToInt(Integer::intValue)
        .sum();

  }

  /**
   * The places which hand an error code to the engine without scoping it.
   *
   * @param repositoryRoot The repository's root directory
   * @param commands The ways in which the adapter hands an error code to the engine
   * @return What was found, in a stable order
   */
  public static List<UnscopedErrorCode> unscopedErrorCodes(
      final Path repositoryRoot,
      final Collection<ErrorCommand> commands) {

    return IdentifiersReachingTheEngine
        .unscopedIdentifiers(repositoryRoot, engineCommands(commands))
        .stream()
        .map(offender -> new UnscopedErrorCode(offender.file(), offender.line(), offender.expression()))
        .toList();

  }

  /**
   * The message of a failing check: which call sites, and what to do about them.
   *
   * @param offenders What {@link #unscopedErrorCodes(Path, Collection)} returned
   * @return A message naming every offending call site
   */
  public static String describeUnscopedErrorCodes(
      final Collection<UnscopedErrorCode> offenders) {

    return """
        %d place(s) hand a BPMN error code to the engine without scoping it:
        %s
        Under 'use-prefix' the model carries the code with the workflow module in front of it, \
        so an unscoped code is one no boundary event catches and the workflow walks past the \
        error path without a word. Put the code through the scoping helper of the class you are \
        in, the way the other call sites do."""
        .formatted(
            offenders.size(),
            offenders
                .stream()
                .map(offender -> "  %s:%d: %s".formatted(offender.file(), offender.line(), offender.expression()))
                .collect(Collectors.joining("\n")));

  }

  private static List<EngineCommand> engineCommands(
      final Collection<ErrorCommand> commands) {

    return commands
        .stream()
        .map(ErrorCommand::toEngineCommand)
        .toList();

  }

}
