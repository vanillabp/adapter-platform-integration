package io.vanillabp.integration.test.utils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;

import io.vanillabp.integration.test.utils.IdentifiersReachingTheEngine.EngineCommand;
import io.vanillabp.integration.test.utils.IdentifiersReachingTheEngine.Kind;
import io.vanillabp.integration.test.utils.IdentifiersReachingTheEngine.UnscopedIdentifier;

/**
 * The scan reads a small repository written for each case. Its sources hold the shapes the
 * adapters use for each kind of identifier: a builder method of a client, a method of an engine
 * service, and a constructor of a command.
 * <p>
 * Each kind has a test which plants one unscoped call site next to a scoped one. Only the
 * unscoped one may be reported, with its kind. So a kind which the scan silently skips makes
 * its test fail.
 */
@ExtendWith(SuppressOutputExtension.class)
public class IdentifiersReachingTheEngineTest {

  private static final List<EngineCommand> COMMANDS = List
      .of(
          EngineCommand.errorCode(Pattern.compile("new\\s+BpmnError\\s*\\("), 0),
          EngineCommand.messageName(Pattern.compile("\\.messageName\\s*\\((?!\\s*\\))"), 0),
          EngineCommand.messageName(Pattern.compile("new\\s+CorrelateMessageCmd\\s*\\("), 0),
          EngineCommand.signalName(Pattern.compile("\\.createSignalEvent\\s*\\("), 0),
          EngineCommand.escalationCode(Pattern.compile("\\.escalationCode\\s*\\((?!\\s*\\))"), 0));

  private static final Path FILE = Path.of("module", "src", "main", "java", "Sample.java");

  @Test
  @DisplayName("An unscoped message name is reported, a scoped one and a getter are not")
  public void anUnscopedMessageNameIsReported(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, """
        class Sample {
          void publish() {
            client.newPublishMessageCommand().messageName(scopedIdentifier(module, name)).send();
            correlationApi.correlateMessage(new CorrelateMessageCmd(
                Scoping.scopedIdentifier(module, name), payload));
          }
          void forgotten() {
            client.newPublishMessageCommand().messageName(request.messageName()).send();
          }
        }
        """);

    assertEquals(
        List.of(new UnscopedIdentifier(Kind.MESSAGE_NAME, FILE, 8, "request.messageName()")),
        IdentifiersReachingTheEngine.unscopedIdentifiers(root, COMMANDS));

  }

  @Test
  @DisplayName("An unscoped signal name is reported, a scoped one is not")
  public void anUnscopedSignalNameIsReported(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, """
        class Sample {
          void broadcast() {
            runtimeService.createSignalEvent(scopedIdentifier(module, signalName)).send();
          }
          void forgotten() {
            runtimeService
                .createSignalEvent(signalName)
                .send();
          }
        }
        """);

    assertEquals(
        List.of(new UnscopedIdentifier(Kind.SIGNAL_NAME, FILE, 7, "signalName")),
        IdentifiersReachingTheEngine.unscopedIdentifiers(root, COMMANDS));

  }

  @Test
  @DisplayName("An unscoped escalation code is reported, a scoped one is not")
  public void anUnscopedEscalationCodeIsReported(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, """
        class Sample {
          void escalate() {
            command.escalationCode(scopedIdentifier(module, code));
          }
          void forgotten() {
            command.escalationCode("ESCALATE");
          }
        }
        """);

    assertEquals(
        List.of(new UnscopedIdentifier(Kind.ESCALATION_CODE, FILE, 6, "\"ESCALATE\"")),
        IdentifiersReachingTheEngine.unscopedIdentifiers(root, COMMANDS));

  }

  @Test
  @DisplayName("An unscoped error code is reported, a scoped one is not")
  public void anUnscopedErrorCodeIsReported(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, """
        class Sample {
          void fail() {
            throw new BpmnError(scopedErrorCode(code));
          }
          void forgotten() {
            throw new BpmnError(code, message);
          }
        }
        """);

    assertEquals(
        List.of(new UnscopedIdentifier(Kind.ERROR_CODE, FILE, 6, "code")),
        IdentifiersReachingTheEngine.unscopedIdentifiers(root, COMMANDS));

  }

  @Test
  @DisplayName("A variable which holds a scoped value is reported, because the scan cannot see into it")
  public void aVariableHoldingAScopedValueIsReported(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, """
        class Sample {
          void broadcast() {
            final var scopedSignalName = scopedIdentifier(module, signalName);
            runtimeService.createSignalEvent(scopedSignalName).send();
          }
        }
        """);

    assertEquals(
        List.of(new UnscopedIdentifier(Kind.SIGNAL_NAME, FILE, 4, "scopedSignalName")),
        IdentifiersReachingTheEngine.unscopedIdentifiers(root, COMMANDS));

  }

  @Test
  @DisplayName("The message of a failing check names each call site with its kind, and what goes wrong for that kind")
  public void theMessageNamesEveryKind(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, """
        class Sample {
          void forgotten() {
            client.newPublishMessageCommand().messageName(name).send();
            runtimeService.createSignalEvent(signalName).send();
          }
        }
        """);

    final var message = IdentifiersReachingTheEngine
        .describeUnscopedIdentifiers(IdentifiersReachingTheEngine.unscopedIdentifiers(root, COMMANDS));

    assertTrue(message.startsWith("2 place(s)"), message);
    assertTrue(message.contains(FILE
        + ":3: a message name name"), message);
    assertTrue(message.contains(FILE
        + ":4: a signal name signalName"), message);
    assertTrue(message.contains("for a message name, no subscription"), message);
    assertTrue(message.contains("for a signal name, no catch event"), message);
    assertFalse(message.contains("for a BPMN error code"), () -> "no error code was found, but: "
        + message);

  }

  @Test
  @DisplayName("Call sites are counted per kind, and a kind without one is named")
  public void callSitesAreCountedPerKind(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, """
        class Sample {
          void run() {
            throw new BpmnError(scopedErrorCode(code));
          }
          void publish() {
            client.newPublishMessageCommand().messageName(scopedIdentifier(module, name)).send();
            correlationApi.correlateMessage(new CorrelateMessageCmd(scopedIdentifier(module, name), payload));
            final var read = event.messageName();
          }
        }
        """);

    assertEquals(
        Map.of(Kind.ERROR_CODE, 1, Kind.MESSAGE_NAME, 2, Kind.SIGNAL_NAME, 0, Kind.ESCALATION_CODE, 0),
        IdentifiersReachingTheEngine.callSites(root, COMMANDS));
    final var notFound = IdentifiersReachingTheEngine.kindsWithoutCallSites(root, COMMANDS);
    assertEquals(List.of(Kind.SIGNAL_NAME, Kind.ESCALATION_CODE), notFound);
    final var message = IdentifiersReachingTheEngine.describeKindsWithoutCallSites(root, notFound);
    assertTrue(message.contains("a signal name or an escalation code reaches the engine"), message);

  }

  @Test
  @DisplayName("A kind which no command carries is not counted, so a check asks only for what it named")
  public void onlyTheNamedKindsAreCounted(
      @TempDir final Path root) throws IOException {

    writeMainSource(root, "class Sample { void run() { throw new BpmnError(scopedErrorCode(code)); } }");

    assertEquals(
        Map.of(Kind.ERROR_CODE, 1),
        IdentifiersReachingTheEngine.callSites(root, List.of(COMMANDS.getFirst())));

  }

  @Test
  @DisplayName("A command without a kind or with a negative argument is refused")
  public void aWrongCommandIsRefused() {

    final var opening = Pattern.compile("x\\(");

    assertThrows(IllegalArgumentException.class, () -> new EngineCommand(null, opening, 0));
    assertThrows(IllegalArgumentException.class, () -> new EngineCommand(Kind.SIGNAL_NAME, null, 0));
    assertThrows(IllegalArgumentException.class, () -> EngineCommand.signalName(opening, -1));

  }

  private static void writeMainSource(
      final Path root,
      final String content) throws IOException {

    final var file = root.resolve(FILE);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content);

  }

}
