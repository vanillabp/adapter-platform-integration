package io.vanillabp.integration.test.utils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Reads the main sources of a repository and finds every place where an identifier of a
 * workflow module is handed to the engine: a BPMN error code, a message name, a signal name or
 * an escalation code. So the build of an adapter can require that each of them is scoped
 * first.
 * <p>
 * Under the name-clash-avoidance mode <code>use-prefix</code>, these identifiers are deployed
 * with the workflow module in front of them. An identifier sent unscoped matches nothing in the
 * deployed model, and nothing says so. The engine takes the command, and the workflow goes on
 * as if it had never been sent. That is why this check reads the source instead of a test for
 * each path. An unscoped identifier compiles fine, and the paths are added one at a time. The
 * path which forgets the scoping is the path nobody wrote a test for.
 * <p>
 * The rule is the same for every adapter and every kind of identifier: it has to be the result
 * of a call to a scoping helper, a method whose name starts with <code>scoped</code>, from
 * whichever class. A variable which holds a scoped value does not count, because the check
 * cannot see what was put into it. What differs between adapters is how an identifier reaches
 * the engine. Each adapter names its commands as {@link EngineCommand}s, one or more per kind.
 * A caller in the coverage gate of an adapter looks like this:
 *
 * <pre>{@code
 * private static final List<EngineCommand> COMMANDS = List.of(
 *     EngineCommand.errorCode(Pattern.compile("new\\s+BpmnError\\s*\\("), 0),
 *     EngineCommand.messageName(Pattern.compile("\\.createMessageCorrelation\\s*\\("), 0),
 *     EngineCommand.signalName(Pattern.compile("\\.createSignalEvent\\s*\\("), 0));
 *
 * final var offenders = IdentifiersReachingTheEngine.unscopedIdentifiers(root, COMMANDS);
 * assertTrue(offenders.isEmpty(), () -> IdentifiersReachingTheEngine.describeUnscopedIdentifiers(offenders));
 * final var notFound = IdentifiersReachingTheEngine.kindsWithoutCallSites(root, COMMANDS);
 * assertTrue(notFound.isEmpty(), () -> IdentifiersReachingTheEngine.describeKindsWithoutCallSites(root, notFound));
 * }</pre>
 *
 * The second assertion matters. A scan which finds nothing passes every rule, for example after
 * a command was renamed. It is asked per kind, so a kind whose commands all went missing does
 * not hide behind the call sites of another kind. An adapter names only the kinds it really
 * sends. A kind it never sends would fail the second assertion.
 * <p>
 * The sources are read as text, not parsed. Comments do not count, and an argument which is
 * itself a call keeps its own commas. A call written through a variable or a method reference
 * is not found.
 * <p>
 * {@link ErrorCodesReachingTheEngine} is the same check for BPMN error codes alone, with the
 * shape it had before the other kinds were added.
 */
public final class IdentifiersReachingTheEngine {

  /**
   * What an identifier has to be built by: a call to one of the scoping helpers, from
   * whichever class. The names of all helpers start with <code>scoped</code>, and that is
   * the part a new call site has to get right.
   */
  private static final Pattern SCOPING_HELPER_CALL = Pattern
      .compile("^(?:[A-Za-z_$][\\w$]*\\s*\\.\\s*)*scoped[A-Za-z]*\\s*\\(");

  /**
   * The kinds of identifier which a workflow module sends to the engine and which carry the
   * prefix of the module under <code>use-prefix</code>.
   */
  public enum Kind {

    /**
     * The <code>errorCode</code> of a <code>bpmn:error</code>.
     */
    ERROR_CODE("a BPMN error code", "no boundary event catches it, and the workflow walks past the error path"),

    /**
     * The <code>name</code> of a <code>bpmn:message</code>.
     */
    MESSAGE_NAME("a message name", "no subscription of the deployed model waits for it, so it correlates with nothing"),

    /**
     * The <code>name</code> of a <code>bpmn:signal</code>.
     */
    SIGNAL_NAME("a signal name", "no catch event of the deployed model listens for it, so the broadcast reaches nobody"),

    /**
     * The <code>escalationCode</code> of a <code>bpmn:escalation</code>.
     */
    ESCALATION_CODE("an escalation code", "no boundary event or event subprocess catches it, so nobody hears of it");

    private final String described;

    private final String whatGoesWrong;

    Kind(
        final String described,
        final String whatGoesWrong) {

      this.described = described;
      this.whatGoesWrong = whatGoesWrong;

    }

    /**
     * How a message names this kind.
     *
     * @return How a message names this kind, for example <code>a message name</code>
     */
    public String described() {

      return described;

    }

  }

  /**
   * One way in which an adapter hands an identifier of one kind to the engine.
   *
   * @param kind Which kind of identifier the command carries
   * @param opening The regular expression for what starts such a call in the source, up to and
   *        including the opening bracket of its argument list. For example
   *        <code>new\s+BpmnError\s*\(</code> for a constructor, or
   *        <code>\.messageName\s*\((?!\s*\))</code> for a method of a command builder. The
   *        look-ahead leaves out a getter of the same name, which reads and sends nothing.
   * @param identifierArgument Which argument of that list is the identifier, counted from
   *        zero
   */
  public record EngineCommand(Kind kind, Pattern opening, int identifierArgument) {

    /**
     * Checks the values at once, so a wrong caller fails before it reads a file.
     *
     * @param kind Which kind of identifier the command carries
     * @param opening What starts such a call, up to and including the opening bracket
     * @param identifierArgument Which argument is the identifier, counted from zero
     */
    public EngineCommand {

      if (kind == null) {
        throw new IllegalArgumentException("An engine command needs the kind of identifier it carries");
      }
      if (opening == null) {
        throw new IllegalArgumentException("An engine command needs the pattern of its opening");
      }
      if (identifierArgument < 0) {
        throw new IllegalArgumentException(
            "The identifier is argument %d of '%s', but arguments are counted from zero"
                .formatted(identifierArgument, opening));
      }

    }

    /**
     * A command which hands a BPMN error code to the engine.
     *
     * @param opening What starts such a call, up to and including the opening bracket
     * @param identifierArgument Which argument is the error code, counted from zero
     * @return A command which hands a BPMN error code to the engine
     */
    public static EngineCommand errorCode(
        final Pattern opening,
        final int identifierArgument) {

      return new EngineCommand(Kind.ERROR_CODE, opening, identifierArgument);

    }

    /**
     * A command which hands a message name to the engine.
     *
     * @param opening What starts such a call, up to and including the opening bracket
     * @param identifierArgument Which argument is the message name, counted from zero
     * @return A command which hands a message name to the engine
     */
    public static EngineCommand messageName(
        final Pattern opening,
        final int identifierArgument) {

      return new EngineCommand(Kind.MESSAGE_NAME, opening, identifierArgument);

    }

    /**
     * A command which hands a signal name to the engine.
     *
     * @param opening What starts such a call, up to and including the opening bracket
     * @param identifierArgument Which argument is the signal name, counted from zero
     * @return A command which hands a signal name to the engine
     */
    public static EngineCommand signalName(
        final Pattern opening,
        final int identifierArgument) {

      return new EngineCommand(Kind.SIGNAL_NAME, opening, identifierArgument);

    }

    /**
     * A command which hands an escalation code to the engine.
     *
     * @param opening What starts such a call, up to and including the opening bracket
     * @param identifierArgument Which argument is the escalation code, counted from zero
     * @return A command which hands an escalation code to the engine
     */
    public static EngineCommand escalationCode(
        final Pattern opening,
        final int identifierArgument) {

      return new EngineCommand(Kind.ESCALATION_CODE, opening, identifierArgument);

    }

  }

  /**
   * One place where an identifier reaches the engine without being scoped.
   *
   * @param kind Which kind of identifier it is
   * @param file The source file, relative to the repository root
   * @param line The line the command is built on, so a failing build can be opened there
   * @param expression The identifier argument as it stands in the source
   */
  public record UnscopedIdentifier(Kind kind, Path file, int line, String expression) {
  }

  private IdentifiersReachingTheEngine() {
  }

  /**
   * How many places of a repository hand an identifier to the engine, scoped or not, per kind.
   * Every kind which one of the commands carries has an entry, the ones with no call site as
   * well.
   *
   * @param repositoryRoot The repository's root directory
   * @param commands The ways in which the adapter hands identifiers to the engine
   * @return The number of call sites found per kind
   */
  public static Map<Kind, Integer> callSites(
      final Path repositoryRoot,
      final Collection<EngineCommand> commands) {

    final var counted = new EnumMap<Kind, Integer>(Kind.class);
    commands.forEach(command -> counted.put(command.kind(), 0));
    for (final var file : mainSources(repositoryRoot)) {
      identifierArgumentsIn(read(file), commands)
          .forEach(argument -> counted.merge(argument.kind(), 1, Integer::sum));
    }
    return Collections.unmodifiableMap(counted);

  }

  /**
   * The kinds which one of the commands carries, but for which no call site was found. A check
   * asserts that this is empty. A scan which finds nothing passes every rule.
   *
   * @param repositoryRoot The repository's root directory
   * @param commands The ways in which the adapter hands identifiers to the engine
   * @return The kinds without a call site, in the order of {@link Kind}
   */
  public static List<Kind> kindsWithoutCallSites(
      final Path repositoryRoot,
      final Collection<EngineCommand> commands) {

    return callSites(repositoryRoot, commands)
        .entrySet()
        .stream()
        .filter(entry -> entry.getValue() == 0)
        .map(Map.Entry::getKey)
        .toList();

  }

  /**
   * The message of a failing check: which kinds were not found, and what that means.
   *
   * @param repositoryRoot The directory which was read
   * @param kinds What {@link #kindsWithoutCallSites(Path, Collection)} returned
   * @return A message naming every kind without a call site
   */
  public static String describeKindsWithoutCallSites(
      final Path repositoryRoot,
      final Collection<Kind> kinds) {

    return """
        The check read the sources below '%s' and found no place where %s reaches the engine. \
        Either a command was renamed, and the check has to learn the new name, or it looks in \
        the wrong directory. Until then it holds nothing for that kind."""
        .formatted(
            repositoryRoot,
            kinds
                .stream()
                .map(Kind::described)
                .collect(Collectors.joining(" or ")));

  }

  /**
   * The places which hand an identifier to the engine without scoping it.
   *
   * @param repositoryRoot The repository's root directory
   * @param commands The ways in which the adapter hands identifiers to the engine
   * @return What was found, in a stable order
   */
  public static List<UnscopedIdentifier> unscopedIdentifiers(
      final Path repositoryRoot,
      final Collection<EngineCommand> commands) {

    final var offenders = new ArrayList<UnscopedIdentifier>();
    for (final var file : mainSources(repositoryRoot)) {
      for (final var argument : identifierArgumentsIn(read(file), commands)) {
        if (!SCOPING_HELPER_CALL.matcher(argument.expression()).find()) {
          offenders
              .add(
                  new UnscopedIdentifier(
                      argument.kind(), repositoryRoot.relativize(file), argument.line(), argument.expression()));
        }
      }
    }
    return List.copyOf(offenders);

  }

  /**
   * The message of a failing check: which call sites, and what to do about them.
   *
   * @param offenders What {@link #unscopedIdentifiers(Path, Collection)} returned
   * @return A message naming every offending call site, and what goes wrong for each kind
   *         among them
   */
  public static String describeUnscopedIdentifiers(
      final Collection<UnscopedIdentifier> offenders) {

    return """
        %d place(s) hand an identifier of a workflow module to the engine without scoping it:
        %s
        Under 'use-prefix' the model carries each such identifier with the workflow module in \
        front of it. So an unscoped one matches nothing, and nothing says so:
        %s
        Put the identifier through the scoping helper of the class you are in, the way the \
        other call sites do."""
        .formatted(
            offenders.size(),
            offenders
                .stream()
                .map(offender -> "  %s:%d: %s %s"
                    .formatted(offender.file(), offender.line(), offender.kind().described(), offender.expression()))
                .collect(Collectors.joining("\n")),
            offenders
                .stream()
                .map(UnscopedIdentifier::kind)
                .distinct()
                .sorted()
                .map(kind -> "  - for %s, %s.".formatted(kind.described(), kind.whatGoesWrong))
                .collect(Collectors.joining("\n")));

  }

  /**
   * The identifier argument of every command built in one source, with the line it stands on.
   */
  private record IdentifierArgument(Kind kind, int offset, int line, String expression) {
  }

  private static List<IdentifierArgument> identifierArgumentsIn(
      final String source,
      final Collection<EngineCommand> commands) {

    final var arguments = new ArrayList<IdentifierArgument>();
    for (final var engineCommand : commands) {
      final var command = engineCommand.opening().matcher(source);
      while (command.find()) {
        if ((command.end() == 0) || (source.charAt(command.end() - 1) != '(')) {
          throw new IllegalArgumentException(
              "The pattern '%s' has to end with the opening bracket of the argument list, but it matched '%s'"
                  .formatted(engineCommand.opening(), command.group()));
        }
        final var identifier = argumentAt(source, command.end(), engineCommand.identifierArgument());
        if (identifier != null) {
          arguments
              .add(
                  new IdentifierArgument(
                      engineCommand.kind(), command.start(), lineOf(source, command.start()), identifier));
        }
      }
    }
    // in the order of the source, whichever command found them
    arguments.sort(Comparator.comparingInt(IdentifierArgument::offset));
    return arguments;

  }

  /**
   * One argument of an argument list, read from the source and not from a parsed tree.
   * <p>
   * The list is split at the commas outside any brackets and outside a string, a character
   * literal or a text block. So an argument which is itself a call keeps its own commas. The
   * expression stays as it is, except for the line breaks and the indentation of a long call.
   * Those become single spaces, so a call site reads the same however it is formatted.
   * Comments are already gone when this reads anything, see
   * {@link #withoutComments(String)}.
   *
   * @param source The whole file
   * @param from The offset right behind the opening bracket
   * @param index Which argument, counted from zero
   * @return The argument, or <code>null</code> where the list holds fewer
   */
  private static String argumentAt(
      final String source,
      final int from,
      final int index) {

    var depth = 0;
    var argument = 0;
    var start = from;
    for (var at = from; at < source.length(); at++) {
      final var skipped = endOfLiteral(source, at);
      if (skipped > at) {
        at = skipped - 1;
        continue;
      }
      final var character = source.charAt(at);
      if ((character == '(') || (character == '[') || (character == '{')) {
        depth++;
      } else if ((character == ']') || (character == '}')) {
        depth--;
      } else if (character == ')') {
        if (depth == 0) {
          return argument == index
              ? folded(source.substring(start, at))
              : null;
        }
        depth--;
      } else if ((character == ',') && (depth == 0)) {
        if (argument == index) {
          return folded(source.substring(start, at));
        }
        argument++;
        start = at + 1;
      }
    }
    return null;

  }

  /**
   * The offset right behind the string, character literal or text block starting at the given
   * position, or that position itself where none of them starts there.
   *
   * @param source The whole file
   * @param at Where to look
   * @return Where to carry on reading
   */
  private static int endOfLiteral(
      final String source,
      final int at) {

    if (source.startsWith("\"\"\"", at)) {
      return endOf(source, at + 3, "\"\"\"");
    }
    final var character = source.charAt(at);
    if ((character == '"') || (character == '\'')) {
      return endOfQuoted(source, at + 1, character);
    }
    return at;

  }

  private static int endOf(
      final String source,
      final int from,
      final String terminator) {

    final var end = source.indexOf(terminator, from);
    return end < 0
        ? source.length()
        : end + terminator.length();

  }

  private static int endOfQuoted(
      final String source,
      final int from,
      final char quote) {

    for (var at = from; at < source.length(); at++) {
      final var character = source.charAt(at);
      if (character == '\\') {
        at++;
      } else if (character == quote) {
        return at + 1;
      }
    }
    return source.length();

  }

  private static String folded(
      final String expression) {

    return expression
        .replaceAll("\\s+", " ")
        .trim();

  }

  private static int lineOf(
      final String source,
      final int offset) {

    return (int) source
        .substring(0, offset)
        .chars()
        .filter(character -> character == '\n')
        .count() + 1;

  }

  private static List<Path> mainSources(
      final Path repositoryRoot) {

    try (var files = Files.walk(repositoryRoot)) {
      return files
          .filter(IdentifiersReachingTheEngine::isMainSourceFile)
          .sorted()
          .toList();
    } catch (final IOException cannotRead) {
      throw new UncheckedIOException(
          "Could not read the main sources below '%s'".formatted(repositoryRoot), cannotRead);
    }

  }

  private static boolean isMainSourceFile(
      final Path file) {

    final var path = file
        .toString()
        .replace('\\', '/');
    return path.endsWith(".java") && path.contains("/src/main/java/") && !path.contains("/target/");

  }

  private static String read(
      final Path file) {

    try {
      return withoutComments(Files.readString(file, StandardCharsets.UTF_8));
    } catch (final IOException cannotRead) {
      throw new UncheckedIOException("Could not read '%s'".formatted(file), cannotRead);
    }

  }

  /**
   * The same source with every comment replaced by spaces, character for character. So the
   * rest stays where it was, and every line number still holds.
   * <p>
   * Two things need this. A javadoc block which shows a call in its text is not a call site.
   * And a comment inside an argument list would end up in the expression this reads.
   *
   * @param source The file as it is written
   * @return The file with its comments turned into spaces
   */
  private static String withoutComments(
      final String source) {

    final var stripped = new StringBuilder(source);
    for (var at = 0; at < stripped.length(); at++) {
      final var literal = endOfLiteral(source, at);
      if (literal > at) {
        at = literal - 1;
        continue;
      }
      final int end;
      if (source.startsWith("//", at)) {
        end = endOf(source, at + 2, "\n") - 1;
      } else if (source.startsWith("/*", at)) {
        end = endOf(source, at + 2, "*/");
      } else {
        continue;
      }
      for (var blank = at; blank < Math.min(end, stripped.length()); blank++) {
        if (stripped.charAt(blank) != '\n') {
          stripped.setCharAt(blank, ' ');
        }
      }
      at = end - 1;
    }
    return stripped.toString();

  }

}
