package io.vanillabp.integration.test.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

import com.mongodb.ConnectionString;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import io.vanillabp.integration.outbox.mongo.MongoPhaseTwoOutboxDispatcher;
import io.vanillabp.integration.spi.PhaseOperationRegistry;
import io.vanillabp.integration.spi.PhaseTwoCall;
import io.vanillabp.integration.spi.PhaseTwoOutbox;
import io.vanillabp.integration.test.utils.Await;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.process.ProcessService;

/**
 * What the MongoDB outbox does with an entry is in the trail as well: that it was planned, also by an
 * extension, that a younger call replaced it, that it is due again after a failure, and that it
 * is blocked. Without these steps the trail of an action would just stop at a failed dispatch.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@SpringBootTest(classes = {
    TestApplication.class, TheTrailOfTheMongoOutboxTest.MongoTrailTestConfiguration.class
}, properties = "vanillabp.outbox.block-after-attempts=2")
@Testcontainers
@DirtiesContext
public class TheTrailOfTheMongoOutboxTest {

  private static final String OPERATION = PayloadExtension.OPERATION_NAME;

  @Container
  static MongoDBContainer mongoDb = new MongoDBContainer(DockerImageName.parse(ContainerImages.MONGODB))
      // MongoDB transactions require a replica set
      .withReplicaSet()
      .waitingFor(Wait.forLogMessage(".*Waiting for connections.*", 1))
      .withExposedPorts(27017);

  @TestConfiguration
  static class MongoTrailTestConfiguration {

    @Bean
    MongoClientSettingsBuilderCustomizer mongoUriCustomizer() {

      return builder -> builder.applyConnectionString(new ConnectionString(mongoDb.getReplicaSetUrl()));

    }

    @Bean
    PayloadExtension payloadExtension(
        final PhaseOperationRegistry registry) {

      return new PayloadExtension(registry);

    }

  }

  @Autowired
  private ProcessService<Aggregate> processService;

  @Autowired
  private TransactionTemplate transactionTemplate;

  @Autowired
  private PhaseTwoOutbox outbox;

  @Autowired
  private RecordingPhaseTwoListener listener;

  @Autowired
  private MongoPhaseTwoOutboxDispatcher dispatcher;

  /**
   * Stops what dispatches the entries, the way it happens when the application ends. The lanes do
   * not start again, so this test runs last.
   */
  private void stopDispatching() {

    dispatcher.stopPolling();

  }

  private final Logger trailLogger = (Logger) LoggerFactory.getLogger("io.vanillabp.trail");

  private final WhatWasLogged logged = new WhatWasLogged();

  /**
   * Keeps what was logged. The outbox writes from a thread of its own.
   */
  private static class WhatWasLogged extends AppenderBase<ILoggingEvent> {

    private final List<String> lines = new CopyOnWriteArrayList<>();

    @Override
    protected void append(
        final ILoggingEvent event) {

      lines.add(event.getFormattedMessage());

    }

  }

  @BeforeEach
  public void readTheTrail() {

    listener.reset();
    logged.setContext((LoggerContext) LoggerFactory.getILoggerFactory());
    logged.start();
    trailLogger.setLevel(Level.DEBUG);
    trailLogger.addAppender(logged);

  }

  @AfterEach
  public void leaveTheLogAsItWas() {

    trailLogger.detachAppender(logged);
    trailLogger.setLevel(null);

  }

  private List<String> trail() {

    return logged.lines;

  }

  private String inATransaction(
      final Supplier<String> work) {

    return transactionTemplate.execute(status -> work.get());

  }

  /**
   * Starts a workflow in the transaction which is running.
   */
  private String startWorkflow(
      final String content) {

    final var aggregate = new Aggregate();
    aggregate.setContent(content);
    return String.valueOf(processService.startWorkflow(aggregate).getId());

  }

  private String startAWorkflow(
      final String content) {

    return inATransaction(() -> startWorkflow(content));

  }

  private static PhaseTwoCall reportOf(
      final String aggregateId,
      final String event) {

    return PayloadExtension.call(aggregateId, event, null);

  }

  private List<String> trailOf(
      final String action,
      final String aggregateId) {

    return trail()
        .stream()
        .filter(line -> line.contains("action=%s,".formatted(action)))
        .filter(line -> line.contains("workflow.aggregate.id=%s".formatted(aggregateId)))
        .toList();

  }

  private static List<String> stepsOf(
      final List<String> trail) {

    return trail
        .stream()
        .map(line -> line.substring(0, line.indexOf(':')))
        .toList();

  }

  private List<String> awaitTheTrail(
      final String action,
      final String aggregateId,
      final String lastStep) {

    Await
        .until(
            () -> stepsOf(trailOf(action, aggregateId)).contains(lastStep),
            Duration.ofSeconds(30),
            "the step %s to be logged".formatted(lastStep));
    return trailOf(action, aggregateId);

  }

  private static String lineOf(
      final List<String> trail,
      final String step) {

    return trail
        .stream()
        .filter(line -> line.startsWith(step
            + ":"))
        .findFirst()
        .orElseThrow(() -> new AssertionError("no step %s in %s".formatted(step, trail)));

  }

  /**
   * The id of the entry which a line names.
   */
  private static String entryNamedBy(
      final String line) {

    final var matcher = Pattern.compile("outbox entry '([^']+)'").matcher(line);
    assertTrue(matcher.find(), "the line names no outbox entry: "
        + line);
    return matcher.group(1);

  }

  @Test
  @Order(1)
  @DisplayName("After a failed dispatch the trail says when the entry is due again, and later that it is blocked")
  public void aDispatchWhichFailsUntilTheEntryIsBlocked() throws Exception {

    listener.failNextDispatches(2);
    final var aggregateId = startAWorkflow("fails until it is blocked");
    final var trail = awaitTheTrail("START_WORKFLOW", aggregateId, "BLOCKED_IN_OUTBOX");

    final var steps = stepsOf(trail);
    assertEquals(
        List.of(
            "DISPATCHED_FROM_OUTBOX",
            "HANDED_TO_ADAPTER",
            "CALLING_BPMS",
            "BPMS_REFUSED",
            "DISPATCH_FAILED",
            "PLANNED_AGAIN_IN_OUTBOX",
            "DISPATCHED_FROM_OUTBOX",
            "HANDED_TO_ADAPTER",
            "CALLING_BPMS",
            "BPMS_REFUSED",
            "DISPATCH_FAILED",
            "BLOCKED_IN_OUTBOX"),
        steps.subList(steps.indexOf("DISPATCHED_FROM_OUTBOX"), steps.size()));

    final var plannedAgain = lineOf(trail, "PLANNED_AGAIN_IN_OUTBOX");
    assertTrue(plannedAgain.matches(".*is due again at \\d{4}-\\d\\d-\\d\\dT.*"), plannedAgain);
    assertTrue(plannedAgain.contains("(1 of 2 attempts used)"), plannedAgain);
    assertTrue(plannedAgain.contains("adapter=test"), plannedAgain);
    final var blocked = lineOf(trail, "BLOCKED_IN_OUTBOX");
    assertTrue(blocked.contains("(2 of 2 attempts used)"), blocked);
    // the class of the failure and not its message, which may hold a value of the application
    for (final var line : List.of(plannedAgain, blocked)) {
      assertTrue(line.contains("Exception"), line);
      assertFalse(line.contains("for testing purposes"), line);
    }

    // all lines about the entry name the same one, so a reader finds it in the store
    final var entry = entryNamedBy(lineOf(trail, "PLANNED_IN_OUTBOX"));
    assertEquals(entry, entryNamedBy(plannedAgain));
    assertEquals(entry, entryNamedBy(blocked));

  }

  @Test
  @Order(2)
  @DisplayName("What an extension plans is in the trail, and so is the younger call which replaces it")
  public void anExtensionPlansAndReplaces() throws Exception {

    final var aggregateId = inATransaction(() -> {
      final var id = startWorkflow("replaced");
      assertTrue(outbox.scheduleReplacingWhatIsStillWaiting(reportOf(id, "replaced")));
      assertTrue(outbox.scheduleReplacingWhatIsStillWaiting(reportOf(id, "replaced")));
      return id;
    });
    final var trail = awaitTheTrail(OPERATION, aggregateId, "DISPATCHED_FROM_OUTBOX");

    assertEquals(
        List.of("PLANNED_IN_OUTBOX", "REPLACED_IN_OUTBOX", "DISPATCHED_FROM_OUTBOX"),
        stepsOf(trail));
    // the younger call takes the row of the one which was waiting
    assertEquals(entryNamedBy(trail.get(0)), entryNamedBy(trail.get(1)));
    trail.forEach(line -> assertTrue(line.contains("workflow.module=test-module"), line));

  }

  @Test
  @Order(3)
  @DisplayName("A call which the outbox drops, because the same one still waits, says so in the trail")
  public void aCallWhichIsDropped() throws Exception {

    final var aggregateId = inATransaction(() -> {
      final var id = startWorkflow("dropped");
      assertTrue(outbox.schedule(reportOf(id, "dropped")));
      assertFalse(outbox.schedule(reportOf(id, "dropped")));
      return id;
    });
    final var trail = awaitTheTrail(OPERATION, aggregateId, "DISPATCHED_FROM_OUTBOX");

    assertEquals(
        List.of("PLANNED_IN_OUTBOX", "DISCARDED_BY_OUTBOX", "DISPATCHED_FROM_OUTBOX"),
        stepsOf(trail));

  }

  @Test
  @Order(4)
  @DisplayName("An entry which was committed while nothing is dispatched says that it waits")
  public void anEntryWhichWaitsForTheFirstPoll() throws Exception {

    stopDispatching();
    final var aggregateId = startAWorkflow("waits for the first poll");
    final var trail = trailOf("START_WORKFLOW", aggregateId);

    assertEquals("KEPT_FOR_THE_FIRST_POLL", stepsOf(trail).getLast());
    assertEquals(
        entryNamedBy(lineOf(trail, "PLANNED_IN_OUTBOX")),
        entryNamedBy(trail.getLast()));

  }

}
