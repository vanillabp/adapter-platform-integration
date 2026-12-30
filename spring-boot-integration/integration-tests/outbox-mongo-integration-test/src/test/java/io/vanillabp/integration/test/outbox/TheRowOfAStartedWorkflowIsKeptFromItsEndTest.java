package io.vanillabp.integration.test.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

import com.mongodb.ConnectionString;

import io.vanillabp.bpmsdouble.DummyDeploymentService;
import io.vanillabp.bpmsdouble.DummyTaskAwarenessSource;
import io.vanillabp.integration.adapter.spi.WorkflowAwareness;
import io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedContext;
import io.vanillabp.integration.delivery.MongoTaskDeliveryLog;
import io.vanillabp.integration.spi.TaskDelivery;
import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.service.WorkflowEnd;

/**
 * The row about a started workflow is kept for its period after the END of the workflow, on Spring Boot
 * with the MongoDB store. The whole application takes part: the cleanup of the store asks the adapter, and the
 * adapter reports the end through the core.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@SpringBootTest(classes = {
    TestApplication.class, TheRowOfAStartedWorkflowIsKeptFromItsEndTest.WhatTheBpmsSays.class
})
@Testcontainers
@DirtiesContext
public class TheRowOfAStartedWorkflowIsKeptFromItsEndTest {

  private static final String MODULE = "test-module";

  private static final String PROCESS = "SampleWorkflowService";

  private static final String ADAPTER = "test";

  @Container
  static MongoDBContainer mongoDb = new MongoDBContainer(DockerImageName.parse(ContainerImages.MONGODB))
      // MongoDB transactions require a replica set
      .withReplicaSet()
      .waitingFor(Wait.forLogMessage(".*Waiting for connections.*", 1))
      .withExposedPorts(27017);

  /**
   * The BPMS a test about started workflows talks to. It answers what the test says, and remembers
   * which workflows it was asked about.
   */
  public static class TheBpmsAnswers implements DummyTaskAwarenessSource {

    /** What the next question is answered with. */
    public static volatile WorkflowAwareness answer = WorkflowAwareness.UNKNOWN_TO_BPMS;

    /** The aggregates of the workflows it was asked about. */
    public static final List<Object> ASKED_ABOUT = new CopyOnWriteArrayList<>();

    @Override
    public WorkflowAwareness awarenessOfTask(
        final String adapterId,
        final Object workflowAggregateId,
        final String taskId) {

      return null;

    }

    @Override
    public WorkflowAwareness awarenessOfWorkflow(
        final String adapterId,
        final Object workflowAggregateId) {

      ASKED_ABOUT.add(workflowAggregateId);
      return answer;

    }

  }

  @TestConfiguration
  static class WhatTheBpmsSays {

    @Bean
    @Order(Ordered.HIGHEST_PRECEDENCE)
    TheBpmsAnswers theBpmsAnswers() {
      return new TheBpmsAnswers();
    }

    @Bean
    MongoClientSettingsBuilderCustomizer mongoUriCustomizer() {
      return builder -> builder.applyConnectionString(
          new ConnectionString(mongoDb.getReplicaSetUrl()));
    }

  }

  @Autowired
  private MongoTaskDeliveryLog deliveryLog;

  @Autowired
  private TransactionTemplate transactionTemplate;

  @Autowired
  @Qualifier("DummyAdapter_DeploymentService_test")
  private DummyDeploymentService dummyAdapter;

  private DummyDeploymentService dummyAdapter() {

    return dummyAdapter;

  }

  private void startedLongAgo(
      final String aggregateId) {

    startedLongAgo(ADAPTER, aggregateId);

  }

  private void startedLongAgo(
      final String adapterId,
      final String aggregateId) {

    transactionTemplate
        .executeWithoutResult(
            status -> deliveryLog
                .recordWorkflowStart(
                    TaskDelivery
                        .workflowStart(
                            adapterId, MODULE, PROCESS, aggregateId, "instance-of-%s".formatted(aggregateId),
                            LONG_AGO)));

  }

  /** Longer ago than the thirty days for which the row is kept. */
  private static final Instant LONG_AGO = Instant.now().minus(Duration.ofDays(40)).truncatedTo(ChronoUnit.MILLIS);

  private TaskDelivery rowOf(
      final String aggregateId) {

    return deliveryLog.workflowStartOf(MODULE, PROCESS, aggregateId).orElse(null);

  }

  /** What an adapter reports when it hears that a workflow ended. */
  private static WorkflowEndedContext theEndOf(
      final String aggregateId,
      final Instant endedAt) {

    return new WorkflowEndedContext() {

      @Override
      public String getWorkflowAggregateId() {
        return aggregateId;
      }

      @Override
      public WorkflowEnd.Kind getKind() {
        return WorkflowEnd.Kind.COMPLETED;
      }

      @Override
      public Instant getEndTime() {
        return endedAt;
      }

      @Override
      public String getAdapterId() {
        return ADAPTER;
      }

      @Override
      public String getWorkflowId() {
        return "instance-of-%s".formatted(aggregateId);
      }

    };

  }

  @Test
  @DisplayName("A workflow which runs keeps its row, an ended one keeps it for the period after its end")
  public void theRowIsKeptFromTheEnd() throws Exception {

    // the BPMS says that the workflow runs
    startedLongAgo("9001");
    TheBpmsAnswers.answer = WorkflowAwareness.ACTIVE;
    deliveryLog.cleanUpExpiredRecords();
    assertNotNull(rowOf("9001"), "the row of a running workflow is gone");
    assertNull(rowOf("9001").taskClosedAt());
    assertEquals(LONG_AGO, rowOf("9001").recordedAt(), "the row still says when the workflow started");

    // an unreachable BPMS deletes nothing
    startedLongAgo("9002");
    TheBpmsAnswers.answer = WorkflowAwareness.BPMS_UNAVAILABLE;
    deliveryLog.cleanUpExpiredRecords();
    assertNotNull(rowOf("9002"), "nobody could answer, so nothing may be deleted");

    // the BPMS says that the workflow ended. Nobody told VanillaBP when, so the period starts now
    startedLongAgo("9003");
    TheBpmsAnswers.answer = WorkflowAwareness.COMPLETED;
    deliveryLog.cleanUpExpiredRecords();
    assertTrue(rowOf("9003").taskClosedAt().isAfter(Instant.now().minusSeconds(60)));

    // the BPMS does not know the workflow
    startedLongAgo("9004");
    TheBpmsAnswers.answer = WorkflowAwareness.UNKNOWN_TO_BPMS;
    deliveryLog.cleanUpExpiredRecords();
    assertNull(rowOf("9004"));

  }

  @Test
  @DisplayName("Where the end was reported, the period counts from it and the BPMS is never asked")
  public void aReportedEndNeedsNoQuestion() throws Exception {

    startedLongAgo("9101");
    startedLongAgo("9102");
    TheBpmsAnswers.answer = WorkflowAwareness.UNKNOWN_TO_BPMS;
    TheBpmsAnswers.ASKED_ABOUT.clear();

    final var yesterday = Instant.now().minus(Duration.ofDays(1)).truncatedTo(ChronoUnit.MILLIS);
    dummyAdapter().notifyWorkflowEnded(MODULE, PROCESS, theEndOf("9101", yesterday));
    dummyAdapter().notifyWorkflowEnded(MODULE, PROCESS, theEndOf("9102", LONG_AGO.plusSeconds(60)));
    deliveryLog.cleanUpExpiredRecords();

    assertEquals(yesterday, rowOf("9101").taskClosedAt());
    assertEquals(LONG_AGO, rowOf("9101").recordedAt());
    assertNull(rowOf("9102"), "its period after the end passed");
    assertEquals(List.of(), TheBpmsAnswers.ASKED_ABOUT);

  }

  @Test
  @DisplayName("The row of an adapter which is not part of the application any more goes after the period")
  public void theAdapterIsGone() throws Exception {

    startedLongAgo("retired", "9201");
    TheBpmsAnswers.ASKED_ABOUT.clear();

    deliveryLog.cleanUpExpiredRecords();

    assertNull(rowOf("9201"), "nobody will ever be able to say whether this workflow runs");
    assertEquals(List.of(), TheBpmsAnswers.ASKED_ABOUT);

  }

  @Test
  @DisplayName("Rows the aggregate keeps do not hold up a younger one, whose aggregate is gone")
  public void moreKeptRowsThanOneRunReads() throws Exception {

    final var twoRowsPerRun = new io.vanillabp.integration.adapter.migration.delivery.ExpiredWorkflowStarts(
        () -> null, row -> "9304".equals(row.workflowAggregateId()), 2);
    for (final var aggregateId : List.of("9301", "9302", "9303", "9304")) {
      startedLongAgo(aggregateId);
      deliveryLog
          .recordWorkflowEnd(
              MODULE, PROCESS, aggregateId, "instance-of-%s".formatted(aggregateId), LONG_AGO
                  .plusSeconds(Long.parseLong(aggregateId)));
    }

    assertEquals(0, twoRowsPerRun.cleanUp(deliveryLog, Duration.ofDays(30)));
    assertEquals(1, twoRowsPerRun.cleanUp(deliveryLog, Duration.ofDays(30)));

    assertNull(rowOf("9304"));
    assertEquals(LONG_AGO.plusSeconds(9301), rowOf("9301").taskClosedAt(), "the end of the workflow stays known");

  }

}
