package io.vanillabp.integration.test.utils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The rule a build can check about a guiding message: it reads as a sentence.
 * <p>
 * A message is the manual which a developer of a VanillaBP application reads when
 * something is wrong. A sentence which fell apart in the source costs them the one
 * explanation they get. This happened once. A text block was pulled onto a single line,
 * but its indentation stayed. The reader got thirteen spaces in the middle of a sentence.
 * It stayed like that over two changes, because nothing reads a message, and nobody
 * diffs a string they did not touch.
 * <p>
 * Two things are checked. A run of spaces between two words is read from the VALUE of a
 * string. A text block loses its indentation on the way to the reader, and the check
 * strips it the way Java does. Two words glued into one are read from the source instead,
 * because the joining hides them. Only the main sources are read. A message which a test
 * writes reaches nobody.
 * <p>
 * Two more rules were measured and left out. A message without a closing full stop cannot
 * be told from a fragment. Most messages are built from several strings, and the end of
 * one string is not the end of a sentence. And no string can answer whether a message
 * names a way out. Sometimes a message which only reports what happened is the right one.
 */
public final class MessageConventions {

  /**
   * Two words with more than one space between them. This is how a sentence pulled apart
   * looks once the indentation is gone.
   * <p>
   * Both sides have to be a word for a reason. A run of spaces which lines up the comments
   * of a configuration sample is there on purpose. So is a second space after a full stop.
   * Neither has a word on its left AND a word on its right, and both appear in this
   * repository.
   */
  private static final Pattern WORDS_PULLED_APART = Pattern.compile("\\w {2,}\\w");

  /**
   * A line of a text block which is continued into the next one and ends with a word.
   * <p>
   * The continuation joins the two lines with nothing between them. So a word at the end
   * of the first line and a word at the start of the second arrive as one word. The value
   * no longer shows this defect, so this reads the source. A line which ends with
   * something else is left alone. A CREATE TABLE broken after its opening bracket is
   * written that way on purpose, and this repository has such lines.
   */
  private static final Pattern CONTINUED_AFTER_A_WORD = Pattern.compile("\\w\\\\$");

  private static final String TEXT_BLOCK_DELIMITER = "\"\"\"";

  /**
   * What a check found: one string whose sentence does not read as one.
   *
   * @param file The source file, relative to the repository root
   * @param line The line the string starts at, so a failing build can be opened there
   * @param text The value of that string, as the developer reads it
   */
  public record BrokenMessage(Path file, int line, String text) {
  }

  private MessageConventions() {
  }

  /**
   * The messages of a repository which carry a run of spaces between two words.
   *
   * @param repositoryRoot The repository's root directory
   * @return What was found, in a stable order
   */
  public static List<BrokenMessage> messagesPulledApart(
      final Path repositoryRoot) {

    try (var files = Files.walk(repositoryRoot)) {
      return files
          .filter(MessageConventions::isMainSourceFile)
          .sorted()
          .flatMap(file -> messagesPulledApartIn(repositoryRoot.relativize(file), read(file)).stream())
          .toList();
    } catch (final IOException cannotRead) {
      throw new UncheckedIOException(
          "Could not read the main sources below '%s'".formatted(repositoryRoot), cannotRead);
    }

  }

  /**
   * The message of a failing check: which strings, and what to do about them.
   *
   * @param offenders What {@link #messagesPulledApart(Path)} returned
   * @return A message naming every offending string
   */
  public static String describeMessagesPulledApart(
      final Collection<BrokenMessage> offenders) {

    return """
        %d message(s) carry a run of spaces between two words, so a developer reads a sentence \
        which fell apart:
        %s
        A text block loses its indentation, and a line of it which was pulled onto the line \
        before keeps the spaces it had. Put the sentence back together and end each line of \
        the text block with a backslash and ONE space."""
        .formatted(
            offenders.size(),
            offenders
                .stream()
                .map(offender -> "  %s:%d: %s".formatted(offender.file(), offender.line(), offender.text()))
                .collect(Collectors.joining("\n")));

  }

  /**
   * The messages of a repository whose continuation glues two words into one.
   *
   * @param repositoryRoot The repository's root directory
   * @return What was found, in a stable order
   */
  public static List<BrokenMessage> messagesGluedTogether(
      final Path repositoryRoot) {

    try (var files = Files.walk(repositoryRoot)) {
      return files
          .filter(MessageConventions::isMainSourceFile)
          .sorted()
          .flatMap(file -> messagesGluedTogetherIn(repositoryRoot.relativize(file), read(file)).stream())
          .toList();
    } catch (final IOException cannotRead) {
      throw new UncheckedIOException(
          "Could not read the main sources below '%s'".formatted(repositoryRoot), cannotRead);
    }

  }

  /**
   * The message of a failing check: which strings, and what to do about them.
   *
   * @param offenders What {@link #messagesGluedTogether(Path)} returned
   * @return A message naming every offending string
   */
  public static String describeMessagesGluedTogether(
      final Collection<BrokenMessage> offenders) {

    return """
        %d line(s) of a text block end with a word and a backslash, so the word at the start of \
        the next line arrives stuck to it:
        %s
        A backslash joins the two lines with nothing between them. Put ONE space before it."""
        .formatted(
            offenders.size(),
            offenders
                .stream()
                .map(offender -> "  %s:%d: %s".formatted(offender.file(), offender.line(), offender.text()))
                .collect(Collectors.joining("\n")));

  }

  /**
   * @param file The source file, for the finding
   * @param source What it holds
   * @return What was found in it
   */
  static List<BrokenMessage> messagesGluedTogetherIn(
      final Path file,
      final String source) {

    final var found = new ArrayList<BrokenMessage>();
    final var lines = source.split("\n", -1);
    for (var lineNumber = 0; lineNumber < (lines.length - 1); lineNumber++) {
      final var line = lines[lineNumber].stripTrailing();
      final var next = lines[lineNumber + 1].strip();
      if (!CONTINUED_AFTER_A_WORD.matcher(line).find() || next.isEmpty()) {
        continue;
      }
      if (Character.isLetterOrDigit(next.charAt(0))) {
        found.add(new BrokenMessage(file, lineNumber + 1, line.strip()));
      }
    }
    return found;

  }

  /**
   * Reads the source once from start to end, the way the compiler reads it. A text block
   * can close and the next one open on the same line, and the formatter writes it like
   * that. So a reader which goes line by line loses track of which delimiter opens and
   * which one closes. Comments are skipped. They reach nobody, and a quote or an
   * apostrophe in a comment would otherwise look like the start of a string.
   *
   * @param file The source file, for the finding
   * @param source What it holds
   * @return What was found in it
   */
  static List<BrokenMessage> messagesPulledApartIn(
      final Path file,
      final String source) {

    final var found = new ArrayList<BrokenMessage>();
    var line = 1;
    var at = 0;
    while (at < source.length()) {
      final int next;
      if (source.startsWith("//", at)) {
        next = endOfLine(source, at);
      } else if (source.startsWith("/*", at)) {
        final var endOfComment = source.indexOf("*/", at + 2);
        next = endOfComment < 0 ? source.length() : endOfComment + 2;
      } else if (source.startsWith(TEXT_BLOCK_DELIMITER, at)) {
        // the text starts on the line after the opening delimiter
        final var text = Math.min(endOfLine(source, at) + 1, source.length());
        final var closing = closingDelimiterOfTextBlock(source, text);
        report(found, file, line, textBlockValue(source.substring(text, closing)));
        next = Math.min(closing + TEXT_BLOCK_DELIMITER.length(), source.length());
      } else if (source.charAt(at) == '"') {
        final var closing = endOfLiteral(source, at + 1, '"');
        report(found, file, line, unescaped(source.substring(at + 1, closing)));
        next = behindLiteral(source, closing, '"');
      } else if (source.charAt(at) == '\'') {
        // a character literal, so a quote inside it does not open a string
        next = behindLiteral(source, endOfLiteral(source, at + 1, '\''), '\'');
      } else {
        next = at + 1;
      }
      line += newlinesBetween(source, at, next);
      at = next;
    }
    return found;

  }

  /**
   * @param found Where a finding is collected
   * @param file The source file
   * @param line The line the string starts at
   * @param value What the developer reads
   */
  private static void report(
      final List<BrokenMessage> found,
      final Path file,
      final int line,
      final String value) {

    for (final var text : value.split("\n", -1)) {
      if (WORDS_PULLED_APART.matcher(text).find()) {
        found.add(new BrokenMessage(file, line, text.strip()));
        return;
      }
    }

  }

  /**
   * @param source The source
   * @param from Where the text of the text block starts
   * @return Where its closing delimiter starts, or the end of the source where it holds
   *         none
   */
  private static int closingDelimiterOfTextBlock(
      final String source,
      final int from) {

    var at = from;
    while (at < source.length()) {
      if (source.charAt(at) == '\\') {
        // an escaped quote does not close the text block
        at += 2;
      } else if (source.startsWith(TEXT_BLOCK_DELIMITER, at)) {
        return at;
      } else {
        at++;
      }
    }
    return source.length();

  }

  /**
   * @param source The source
   * @param from The first character inside the literal
   * @param quote The character which closes it
   * @return Where the closing character is, or where the line ends if it holds none
   */
  private static int endOfLiteral(
      final String source,
      final int from,
      final char quote) {

    var at = from;
    while (at < source.length()) {
      final var character = source.charAt(at);
      if ((character == quote) || (character == '\n')) {
        return at;
      }
      at += character == '\\' ? 2 : 1;
    }
    return source.length();

  }

  /**
   * @param source The source
   * @param end What {@link #endOfLiteral(String, int, char)} returned
   * @param quote The character which closes the literal
   * @return Where reading goes on
   */
  private static int behindLiteral(
      final String source,
      final int end,
      final char quote) {

    final var closed = (end < source.length()) && (source.charAt(end) == quote);
    return closed ? end + 1 : Math.min(end, source.length());

  }

  private static int endOfLine(
      final String source,
      final int from) {

    final var end = source.indexOf('\n', from);
    return end < 0 ? source.length() : end;

  }

  private static int newlinesBetween(
      final String source,
      final int from,
      final int to) {

    var newlines = 0;
    for (var at = from; at < Math.min(to, source.length()); at++) {
      if (source.charAt(at) == '\n') {
        newlines++;
      }
    }
    return newlines;

  }

  /**
   * What a text block hands the reader. Java takes off the indentation the way
   * {@link String#stripIndent()} does, the line before the closing delimiter included.
   * Then it joins the lines which end with a backslash.
   *
   * @param text What the source holds between the line of the opening delimiter and the
   *          closing delimiter
   * @return The value, its lines separated by a newline
   */
  private static String textBlockValue(
      final String text) {

    return unescaped(text.stripIndent().replace("\\\n", ""));

  }

  /**
   * The escapes this check has to resolve. A newline written as an escape starts a new
   * line. Two spaces after it are then an indentation, not a gap in a sentence. Everything
   * else stays as it is, because no other escape turns into a space.
   *
   * @param text What the source holds
   * @return What the reader gets
   */
  private static String unescaped(
      final String text) {

    return text
        .replace("\\n", "\n")
        .replace("\\\"", "\"");

  }

  private static boolean isMainSourceFile(
      final Path file) {

    final var path = file.toString().replace('\\', '/');
    if (!path.endsWith(".java") || path.contains("/target/")) {
      // a generated copy below 'target' is not a source, and the check must not judge it
      return false;
    }
    // 'src/main/java' also matches the per-release-line sources of an adapter
    return path.contains("/src/main/java");

  }

  private static String read(
      final Path file) {

    try {
      return Files.readString(file, StandardCharsets.UTF_8);
    } catch (final IOException cannotRead) {
      throw new UncheckedIOException("Could not read '%s'".formatted(file), cannotRead);
    }

  }

}
