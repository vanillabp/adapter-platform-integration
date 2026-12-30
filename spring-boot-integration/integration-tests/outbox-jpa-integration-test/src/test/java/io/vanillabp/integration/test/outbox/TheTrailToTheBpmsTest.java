package io.vanillabp.integration.test.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.slf4j.LoggerFactory;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.ResolvableType;
import org.springframework.transaction.support.TransactionTemplate;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import io.vanillabp.bpmsdouble.DummyPhaseTwoListener;
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;
import io.vanillabp.integration.spi.observability.LogContext;
import io.vanillabp.integration.test.utils.Await;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.process.ProcessService;

/**
 * With DEBUG on, a reader follows one call of the <code>ProcessService</code> step by step to
 * the BPMS, on Spring Boot. And without DEBUG, VanillaBP says nothing at all during normal work.
 * <p>
 * The call crosses a commit and a thread on the way. So the test uses the real outbox.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
public class TheTrailToTheBpmsTest {

  private static final Duration UNTIL_IT_HAPPENED = Duration.ofSeconds(30);

  /**
   * What the BPMS calls the workflow of an aggregate, as a real adapter reports it.
   */
  private static final String WORKFLOW_ID_OF_THE_BPMS = "instance-%s";

  @Configuration
  static class ABpmsWhichNamesItsWorkflows {

    @Bean
    DummyPhaseTwoListener namesTheWorkflow() {

      return new DummyPhaseTwoListener() {

        @Override
        public void startedWorkflowPhaseTwo(
            final Object workflowAggregateId) {
          // the listener of the test application records it
        }

        @Override
        public String workflowIdOf(
            final String adapterId,
            final Object workflowAggregateId) {

          return WORKFLOW_ID_OF_THE_BPMS.formatted(workflowAggregateId);

        }

      };

    }

  }

  /**
   * Keeps what was logged. The outbox writes from a thread of its own.
   */
  private static class WhatWasLogged extends AppenderBase<ILoggingEvent> {

    private final List<ILoggingEvent> events = new CopyOnWriteArrayList<>();

    @Override
    protected void append(
        final ILoggingEvent event) {

      event.getMDCPropertyMap(); // read on the thread which logs
      events.add(event);

    }

    private List<String> trail() {

      return events
          .stream()
          .filter(event -> event.getLoggerName().equals("io.vanillabp.trail"))
          .map(ILoggingEvent::getFormattedMessage)
          .toList();

    }

    private List<String> steps() {

      return trail()
          .stream()
          .map(line -> line.substring(0, line.indexOf(':')))
          .toList();

    }

  }

  private final WhatWasLogged logged = new WhatWasLogged();

  private Logger vanillaBp;

  @BeforeEach
  public void prepareTheLog() {

    logged.setContext((LoggerContext) LoggerFactory.getILoggerFactory());
    logged.start();

  }

  @AfterEach
  public void leaveTheLogAsItWas() {

    if (vanillaBp != null) {
      vanillaBp.detachAppender(logged);
    }

  }

  private ConfigurableApplicationContext runApplication(
      final String database,
      final String levelOfVanillaBp) {

    final var context = new SpringApplicationBuilder(TestApplication.class, ABpmsWhichNamesItsWorkflows.class)
        .web(WebApplicationType.NONE)
        .run(
            "--spring.datasource.url=jdbc:h2:mem:trail-%s;DB_CLOSE_DELAY=-1".formatted(database),
            "--logging.level.io.vanillabp=%s".formatted(levelOfVanillaBp));
    // from here on the application does its normal work. What a start says is over
    vanillaBp = (Logger) LoggerFactory.getLogger("io.vanillabp");
    vanillaBp.addAppender(logged);
    return context;

  }

  @SuppressWarnings("unchecked")
  private static ProcessService<Aggregate> processServiceOf(
      final ConfigurableApplicationContext context) {

    return (ProcessService<Aggregate>) context
        .getBeanProvider(ResolvableType.forClassWithGenerics(ProcessService.class, Aggregate.class))
        .getObject();

  }

  private static Aggregate startAWorkflow(
      final ConfigurableApplicationContext context) {

    final var started = context
        .getBean(TransactionTemplate.class)
        .execute(status -> {
          final var aggregate = new Aggregate();
          aggregate.setContent("personal data of Jane Doe");
          return processServiceOf(context).startWorkflow(aggregate);
        });
    assertNotNull(started);
    return started;

  }

  private void awaitStep(
      final String step,
      final int times) {

    Await
        .until(
            () -> logged.steps().stream().filter(step::equals).count() >= times,
            UNTIL_IT_HAPPENED,
            Duration.ofMillis(50),
            "the step %s to be logged".formatted(step));

  }

  @Test
  @DisplayName("The start of a workflow is followed from the ProcessService to the BPMS")
  public void theStartOfAWorkflow() {

    try (var context = runApplication("start", "DEBUG")) {

      final var aggregateId = startAWorkflow(context).getId();
      awaitStep("ADAPTER_RETURNED", 1);

      assertEquals(
          List.of(
              "CALLED_BY_APPLICATION",
              "AGGREGATE_SAVED",
              "BPMS_ELECTED",
              "CHECKED_BY_ADAPTER",
              "PLANNED_IN_OUTBOX",
              "DISPATCHED_FROM_OUTBOX",
              "HANDED_TO_ADAPTER",
              "CALLING_BPMS",
              "BPMS_ANSWERED",
              "ADAPTER_RETURNED"),
          logged.steps());

      final var trail = logged.trail();
      trail.forEach(line -> {
        assertTrue(line.contains("action=START_WORKFLOW"), line);
        assertTrue(line.contains("workflow.module=test-module"), line);
        assertTrue(line.contains("bpmn.process=SampleWorkflowService"), line);
        assertTrue(!line.contains("Jane Doe"), "a value of the aggregate is in the log: "
            + line);
      });
      // the id is generated, so the first line cannot have it. Every other line does
      trail
          .subList(1, trail.size())
          .forEach(line -> assertTrue(line.contains("workflow.aggregate.id=%s,".formatted(aggregateId)) || line
              .contains("workflow.aggregate.id=%s]".formatted(aggregateId)), line));
      trail
          .subList(2, trail.size())
          .forEach(line -> assertTrue(line.contains("adapter=test"), line));
      // the adapter told the id which the BPMS gave the workflow
      final var workflowId = "workflow.id=%s".formatted(WORKFLOW_ID_OF_THE_BPMS.formatted(aggregateId));
      trail
          .subList(8, trail.size())
          .forEach(line -> assertTrue(line.contains(workflowId), line));

    }

  }

  @Test
  @DisplayName("The correlation of a message names the message, and the MDC names the workflow as well")
  public void theCorrelationOfAMessage() {

    try (var context = runApplication("message", "DEBUG")) {

      final var aggregate = startAWorkflow(context);
      awaitStep("ADAPTER_RETURNED", 1);
      final var before = logged.trail().size();

      context.getBean(SteerableTaskAwarenessSource.class).answerWorkflowProbesWith(WorkflowAwareness.ACTIVE);
      context
          .getBean(TransactionTemplate.class)
          .execute(status -> processServiceOf(context).correlateMessage(aggregate, "PaymentReceived"));
      awaitStep("ADAPTER_RETURNED", 2);

      final var trail = logged.trail().subList(before, logged.trail().size());
      assertEquals(
          List.of(
              "CALLED_BY_APPLICATION",
              "AGGREGATE_SAVED",
              "BPMS_ELECTED",
              "CHECKED_BY_ADAPTER",
              "PLANNED_IN_OUTBOX",
              "DISPATCHED_FROM_OUTBOX",
              "BPMS_ELECTED",
              "HANDED_TO_ADAPTER",
              "CALLING_BPMS",
              "BPMS_ANSWERED",
              "ADAPTER_RETURNED"),
          trail.stream().map(line -> line.substring(0, line.indexOf(':'))).toList());
      assertTrue(trail.getFirst().contains("PaymentReceived"), trail.getFirst());
      // both elections say where their answer came from
      trail
          .stream()
          .filter(line -> line.startsWith("BPMS_ELECTED"))
          .forEach(
              line -> assertTrue(line.contains("the cache names the adapter, and the adapter confirmed it"), line));
      trail
          .forEach(line -> assertTrue(line.contains("workflow.aggregate.id=%s".formatted(aggregate.getId())), line));

      final var called = logged.events
          .stream()
          .filter(event -> event.getFormattedMessage().equals(trail.getFirst()))
          .findFirst()
          .orElseThrow()
          .getMDCPropertyMap();
      assertEquals("CORRELATE_MESSAGE", called.get(LogContext.ACTION));
      assertEquals(aggregate.getId().toString(), called.get(LogContext.WORKFLOW_AGGREGATE_ID));
      LogContext.KEYS
          .forEach(key -> assertNull(org.slf4j.MDC.get(key), "the call left the key '%s' behind"
              .formatted(key)));

    }

  }

  @Test
  @DisplayName("A call which is refused says so, and its last line still names the workflow")
  public void aCallWhichIsRefused() {

    try (var context = runApplication("refused", "DEBUG")) {

      final var aggregate = new Aggregate();
      aggregate.setContent("unknown to the BPMS");
      assertThrows(
          RuntimeException.class,
          () -> context
              .getBean(TransactionTemplate.class)
              .execute(status -> processServiceOf(context).correlateMessage(aggregate, "PaymentReceived")));

      assertEquals("CALL_FAILED", logged.steps().getLast());
      final var lastLine = logged.trail().getLast();
      assertTrue(lastLine.contains("action=CORRELATE_MESSAGE"), lastLine);
      assertTrue(lastLine.contains("workflow.aggregate.id="), lastLine);

    }

  }

  @Test
  @DisplayName("A dispatch which fails says so, and the next attempt follows in the trail")
  public void aDispatchWhichFails() {

    try (var context = runApplication("failure", "DEBUG")) {

      context.getBean(RecordingPhaseTwoListener.class).failNextDispatches(1);
      startAWorkflow(context);
      awaitStep("ADAPTER_RETURNED", 1);

      final var steps = logged.steps();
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
              "BPMS_ANSWERED",
              "ADAPTER_RETURNED"),
          steps.subList(steps.indexOf("DISPATCHED_FROM_OUTBOX"), steps.size()));

    }

  }

  @Test
  @DisplayName("The start says once what was deployed, and normal work says nothing at INFO")
  public void normalWorkIsSilent(
      final CapturedOutput output) {

    try (var context = runApplication("silent", "INFO")) {

      assertTrue(
          output.getAll().contains("VanillaBP deployed workflow module 'test-module' to the adapter(s) 'test': "),
          output.getAll());

      final var listener = context.getBean(RecordingPhaseTwoListener.class);
      listener.reset();
      final var aggregate = startAWorkflow(context);
      // each operation waits for the one before it. Two entries of one aggregate keep their
      // order, so the last one is dispatched after everything else was said
      context.getBean(SteerableTaskAwarenessSource.class).answerWorkflowProbesWith(WorkflowAwareness.ACTIVE);
      context
          .getBean(TransactionTemplate.class)
          .execute(status -> processServiceOf(context).correlateMessage(aggregate, "PaymentReceived"));
      Await
          .until(
              () -> listener.getCorrelatedMessages().size() == 1,
              UNTIL_IT_HAPPENED,
              Duration.ofMillis(50),
              "the message to be correlated");

      assertEquals(
          List.of(),
          logged.events
              .stream()
              // the double is a test tool. Its lines are read by tests, so it keeps them at INFO
              .filter(event -> !event.getLoggerName().startsWith("io.vanillabp.bpmsdouble"))
              .filter(event -> event.getLevel().isGreaterOrEqual(Level.INFO))
              .map(event -> "%s %s".formatted(event.getLevel(), event.getFormattedMessage()))
              .toList());

    }

  }

}
