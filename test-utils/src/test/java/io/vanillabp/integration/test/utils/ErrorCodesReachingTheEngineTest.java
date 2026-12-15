package io.vanillabp.integration.test.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import io.vanillabp.integration.test.utils.ErrorCodesReachingTheEngine.ErrorCommand;
import io.vanillabp.integration.test.utils.ErrorCodesReachingTheEngine.UnscopedErrorCode;

/**
 * The scan reads a small repository written for each case. Its sources hold the shapes the
 * adapters use: a constructor which takes the error code first, a command whose error code is
 * the second argument, and a builder method.
 */
@ExtendWith(SuppressOutputExtension.class)
public class ErrorCodesReachingTheEngineTest {

  private static final List<ErrorCommand> COMMANDS = List
      .of(
          new ErrorCommand(Pattern.compile("new\\s+BpmnError\\s*\\("), 0),
          new ErrorCommand(Pattern.compile("new\\s+CompleteTaskByErrorCmd\\s*\\("), 1),
          new ErrorCommand(Pattern.compile("\\.errorCode\\s*\\("), 0));

  @Test
  @DisplayName("A scoped error code passes, whichever class the helper is called on")
  public void aScopedErrorCodePasses(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, "Scoped.java", """
        class Scoped {
          void run() {
            throw new BpmnError(scopedErrorCode(code));
          }
          void send() {
            engine.execute(new CompleteTaskByErrorCmd(taskId, Scoping.scopedIdentifier(module, code, id), vars));
          }
          void build() {
            client
                .newThrowErrorCommand(key)
                .errorCode(
                    NameClashAvoidanceSupport
                        .scopedIdentifier(scoping, module, code, adapterId))
                .send();
          }
        }
        """);

    assertEquals(List.of(), ErrorCodesReachingTheEngine.unscopedErrorCodes(root, COMMANDS));
    assertEquals(3, ErrorCodesReachingTheEngine.callSites(root, COMMANDS));

  }

  @Test
  @DisplayName("An unscoped error code is reported with its file, line and expression")
  public void anUnscopedErrorCodeIsReported(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, "Unscoped.java", """
        class Unscoped {
          void run() {
            throw new BpmnError(String.valueOf(code));
          }
          void send() {
            engine.execute(new CompleteTaskByErrorCmd(
                taskId,
                code,
                Map.of("a", "b, c")));
          }
        }
        """);

    final var offenders = ErrorCodesReachingTheEngine.unscopedErrorCodes(root, COMMANDS);

    final var file = Path.of("module", "src", "main", "java", "Unscoped.java");
    assertEquals(
        List
            .of(
                new UnscopedErrorCode(file, 3, "String.valueOf(code)"),
                new UnscopedErrorCode(file, 6, "code")),
        offenders);
    final var message = ErrorCodesReachingTheEngine.describeUnscopedErrorCodes(offenders);
    assertTrue(
        message.startsWith("2 place(s)") && message.contains(file
            + ":6: code"),
        () -> "the message has to count and name every call site, but it is: "
            + message);

  }

  @Test
  @DisplayName("Comments, test sources and build output are not read")
  public void onlyTheMainSourcesCount(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, "Commented.java", """
        /**
         * Throws {@code new BpmnError(code)} where the task asks for it.
         */
        class Commented {
          // new BpmnError(code)
          /* new BpmnError(code) */
        }
        """);
    final var test = root.resolve("module/src/test/java/ATest.java");
    Files.createDirectories(test.getParent());
    Files.writeString(test, "class ATest { Object e = new BpmnError(code); }");
    final var built = root.resolve("module/target/src/main/java/Generated.java");
    Files.createDirectories(built.getParent());
    Files.writeString(built, "class Generated { Object e = new BpmnError(code); }");

    assertEquals(0, ErrorCodesReachingTheEngine.callSites(root, COMMANDS));

  }

  @Test
  @DisplayName("A pattern which does not end with the opening bracket is refused")
  public void aPatternWithoutTheBracketIsRefused(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, "Any.java", "class Any { Object e = new BpmnError(code); }");
    final var withoutBracket = List.of(new ErrorCommand(Pattern.compile("new\\s+BpmnError"), 0));

    final var refused = assertThrows(
        IllegalArgumentException.class,
        () -> ErrorCodesReachingTheEngine.callSites(root, withoutBracket));

    assertTrue(
        refused.getMessage().contains("opening bracket"),
        () -> "the message has to say what the pattern lacks, but it is: "
            + refused.getMessage());
    assertThrows(
        IllegalArgumentException.class,
        () -> new ErrorCommand(Pattern.compile("x\\("), -1));

  }

  private static void writeMainSource(
      final Path root,
      final String name,
      final String content) throws IOException {

    final var file = root.resolve("module/src/main/java").resolve(name);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content);

  }

}
