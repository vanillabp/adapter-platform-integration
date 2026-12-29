package io.vanillabp.integration.test.cancelation;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import javax.sql.DataSource;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.PlatformTransactionManager;

import io.vanillabp.bpmsdouble.DummyDeploymentService;
import io.vanillabp.bpmsdouble.DummyTaskWiringSource;
import io.vanillabp.bpmsdouble.springboot.DummyAdapterConfiguration;
import io.vanillabp.bpmsdouble.springboot.DummyAdapterProcessServiceConfiguration;
import io.vanillabp.integration.adapter.migration.delivery.JdbcTaskDeliveryStore;
import io.vanillabp.integration.adapter.spi.workflowend.WorkflowEndedContext;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskOutcome;
import io.vanillabp.integration.delivery.JdbcTaskDeliveryLog;
import io.vanillabp.integration.delivery.JdbcTaskDeliveryLogAutoConfiguration;
import io.vanillabp.integration.processservice.SpringBootMigrationAdapterAutoConfiguration;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.spi.TaskDelivery;
import io.vanillabp.integration.test.TestPersistenceConfiguration;
import io.vanillabp.integration.test.TestPhaseTwoOutboxConfiguration;
import io.vanillabp.integration.test.WorkflowModuleConfiguration;
import io.vanillabp.integration.test.deployment.DeploymentTest;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.springboot.SpringBootTestApplication;
import io.vanillabp.integration.workflowmodule.WorkflowModuleAutoConfiguration;
import io.vanillabp.spi.service.WorkflowEnd;

/**
 * Acceptance test on Spring Boot. An adapter reports the end of a workflow and names the
 * workflow. Then every task which the core still believes is open in that workflow reaches
 * the application as canceled. This happens before <code>&#64;WorkflowEnded</code> runs.
 * <p>
 * The cases which must NOT derive anything are here too. They make sure the feature only
 * adds behavior and changes nothing which worked before: an end which names no workflow,
 * and a record which belongs to another adapter.
 */
@ExtendWith(SuppressOutputExtension.class)
public class DerivedCancelationTest {

  private static final String MODULE = "test-module";

  private static final String PROCESS = "CancelProcess";

  private static final String ADAPTER = "test";

  /**
   * In-memory persistence of the test aggregate, plus the H2 database which the delivery
   * log writes its records into. The aggregate is copied on save and on load. So a handler
   * which threw leaves none of its changes behind.
   */
  @Configuration
  static class CancelConfiguration {

    static final Map<String, CancelAggregate> AGGREGATES = new ConcurrentHashMap<>();

    @Bean
    AggregatePersistenceAware<CancelAggregate> cancelPersistence() {

      return new AggregatePersistenceAware<>() {

        @Override
        public Class<CancelAggregate> getAggregateClass() {
          return CancelAggregate.class;
        }

        @Override
        public CancelAggregate save(
            final CancelAggregate aggregate) {
          AGGREGATES.put(aggregate.getId(), copyOf(aggregate));
          return aggregate;
        }

        @Override
        public Object getAggregateId(
            final CancelAggregate aggregate) {
          return aggregate.getId();
        }

        @Override
        public Class<?> getAggregateIdType() {
          return String.class;
        }

        @Override
        public CancelAggregate loadById(
            final Object aggregateId) {
          final var stored = AGGREGATES.get(aggregateId);
          return stored != null
              ? copyOf(stored)
              : null;
        }

      };

    }

    private static CancelAggregate copyOf(
        final CancelAggregate aggregate) {

      final var copy = new CancelAggregate();
      copy.setId(aggregate.getId());
      copy.setWhatArrived(aggregate.getWhatArrived());
      return copy;

    }

    @Bean
    DataSource cancelDataSource() {

      return new EmbeddedDatabaseBuilder()
          .setType(EmbeddedDatabaseType.H2)
          .generateUniqueName(true)
          .build();

    }

    @Bean
    PlatformTransactionManager transactionManager(
        final DataSource cancelDataSource) {

      return new DataSourceTransactionManager(cancelDataSource);

    }

    /**
     * The BPMS which this test elects. It knows every workflow it is asked about, and it
     * writes down which id the election passed to it.
     */
    static final java.util.List<String> WORKFLOW_IDS_THE_ELECTION_PASSED = new java.util.concurrent.CopyOnWriteArrayList<>();

    @Bean
    io.vanillabp.bpmsdouble.DummyTaskAwarenessSource cancelAwarenessSource() {

      return new io.vanillabp.bpmsdouble.DummyTaskAwarenessSource() {

        @Override
        public io.vanillabp.integration.adapter.spi.WorkflowAwareness awarenessOfTask(
            final String adapterId,
            final Object workflowAggregateId,
            final String taskId) {
          return io.vanillabp.integration.adapter.spi.WorkflowAwareness.ACTIVE;
        }

        @Override
        public io.vanillabp.integration.adapter.spi.WorkflowAwareness awarenessOfWorkflow(
            final String adapterId,
            final Object workflowAggregateId,
            final String workflowId) {
          WORKFLOW_IDS_THE_ELECTION_PASSED.add(String.valueOf(workflowId));
          return io.vanillabp.integration.adapter.spi.WorkflowAwareness.ACTIVE;
        }

      };

    }

    @Bean
    DummyTaskWiringSource cancelTaskWiringSource() {

      return (
          adapterId,
          workflowModuleId,
          bpmnProcessId) -> PROCESS.equals(bpmnProcessId)
              ? List
                  .of(
                      new BpmnTaskSpec("Activity_Signature", "awaitSignature"),
                      new BpmnTaskSpec("Activity_Approval", "awaitApproval"),
                      new BpmnTaskSpec("Activity_Payment", "awaitPayment"),
                      new BpmnTaskSpec("Activity_Delivery", "awaitDelivery"))
              : List.of();

    }

  }

  private static final String APPLICATION_YAML = """
      vanillabp:
        adapters:
          test:
            type: dummy
            test: 1
        workflow-modules:
          test-module:
            adapters:
              test:
                resources-location: classpath*:test-module/processes/cancelation
            workflows:
              CancelProcess:
                allow-full-sync-with-bpms: true
      """;

  private ConfigurableApplicationContext runTestApplication(
      final SpringBootTestApplication testApp) {

    return testApp
        .applicationBuilder(
            DummyAdapterConfiguration.class,
            DummyAdapterProcessServiceConfiguration.class,
            WorkflowModuleAutoConfiguration.class,
            SpringBootMigrationAdapterAutoConfiguration.class,
            TestPersistenceConfiguration.class, TestPhaseTwoOutboxConfiguration.class,
            CancelWorkflowService.class,
            WorkflowModuleConfiguration.class,
            CancelConfiguration.class,
            JdbcTaskDeliveryLogAutoConfiguration.class,
            DeploymentTest.TestConfig.class)
        .run();

  }

  private SpringBootTestApplication buildTestApp() throws IOException {

    return SpringBootTestApplication.builder()
        .addResource("META-INF/workflow-module")
        .addResource("application.yaml", APPLICATION_YAML)
        .hideResource("META-INF/workflow-module")
        .hideResource("application.yaml")
        .build();

  }

  private TaskInvocationContext delivery(
      final String taskDefinition,
      final String aggregateId,
      final String taskId) {

    return new TaskInvocationContext() {

      @Override
      public String getAdapterId() {
        return ADAPTER;
      }

      @Override
      public String getTaskDefinition() {
        return taskDefinition;
      }

      @Override
      public String getWorkflowAggregateId() {
        return aggregateId;
      }

      @Override
      public String getTaskId() {
        return taskId;
      }

      @Override
      public String getDeliveryId() {
        return "job-of-"
            + taskId;
      }

      @Override
      public String getWorkflowId() {
        return "workflow-of-"
            + aggregateId;
      }

    };

  }

  /**
   * The notification a real adapter builds when a workflow ended.
   *
   * @param aggregateId The aggregate of the ended workflow
   * @param workflowId What the BPMS calls that workflow, or <code>null</code> where the
   *          adapter names none
   */
  private WorkflowEndedContext workflowEnded(
      final String aggregateId,
      final String workflowId) {

    return new WorkflowEndedContext() {

      @Override
      public String getAdapterId() {
        return ADAPTER;
      }

      @Override
      public String getWorkflowAggregateId() {
        return aggregateId;
      }

      @Override
      public String getWorkflowId() {
        return workflowId;
      }

      @Override
      public WorkflowEnd.Kind getKind() {
        // COMPLETED on purpose. A terminate end event ends a Camunda 8 instance this way and
        // takes the open tasks with it. So the kind must not decide
        return WorkflowEnd.Kind.COMPLETED;
      }

      @Override
      public Instant getEndTime() {
        return Instant.now();
      }

    };

  }

  private void storeAggregate(
      final String id) {

    final var aggregate = new CancelAggregate();
    aggregate.setId(id);
    CancelConfiguration.AGGREGATES.put(id, aggregate);

  }

  private int openRecordCount(
      final ConfigurableApplicationContext context,
      final String aggregateId) {

    return new JdbcTemplate(context.getBean(DataSource.class))
        .queryForObject(
            """
                SELECT COUNT(*) FROM %s WHERE AGGREGATE_ID = ? AND OUTCOME = 'COMPLETION_PENDING' \
                AND TASK_CLOSED_AT IS NULL"""
                .formatted(JdbcTaskDeliveryStore.DEFAULT_TABLE_NAME),
            Integer.class,
            aggregateId);

  }

  @Test
  @DisplayName("Every task open in an ended workflow is reported as canceled, and then the end is")
  public void theEndOfAWorkflowCancelsWhatItWasWaitingFor() throws IOException {

    CancelConfiguration.AGGREGATES.clear();
    CancelWorkflowService.CANCELATIONS_WHICH_FAIL.set(0);

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      final var dummyAdapter = context.getBean("DummyAdapter_DeploymentService_test", DummyDeploymentService.class);

      storeAggregate("4711");
      Assertions
          .assertEquals(
              WorkflowTaskOutcome.Kind.COMPLETION_PENDING,
              dummyAdapter.invokeTask(MODULE, PROCESS, delivery("awaitSignature", "4711", "task-1")).kind());
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("awaitApproval", "4711", "task-2"));
      Assertions.assertEquals(2, openRecordCount(context, "4711"));

      dummyAdapter.notifyWorkflowEnded(MODULE, PROCESS, workflowEnded("4711", "workflow-of-4711"));

      Assertions
          .assertEquals(
              "task-1,task-2,ended",
              CancelConfiguration.AGGREGATES.get("4711").getWhatArrived(),
              "both tasks reach the application as canceled, oldest first, and the end runs after them");
      Assertions
          .assertEquals(
              0,
              openRecordCount(context, "4711"),
              "and both records are closed, so nothing derives them a second time");

      // the same notification once more, because that is what at-least-once means. The
      // records are closed, so nothing is reported again
      dummyAdapter.notifyWorkflowEnded(MODULE, PROCESS, workflowEnded("4711", "workflow-of-4711"));
      Assertions
          .assertEquals(
              "task-1,task-2,ended,ended",
              CancelConfiguration.AGGREGATES.get("4711").getWhatArrived(),
              "the end is reported again, the cancellations are not");

    }

  }

  @Test
  @DisplayName("An end which names no workflow derives nothing, and a record of another adapter is left alone")
  public void whatMustNotBeDerived() throws IOException {

    CancelConfiguration.AGGREGATES.clear();
    CancelWorkflowService.CANCELATIONS_WHICH_FAIL.set(0);

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      final var dummyAdapter = context.getBean("DummyAdapter_DeploymentService_test", DummyDeploymentService.class);
      final var deliveryLog = context.getBean(JdbcTaskDeliveryLog.class);

      // (a) an adapter which names no workflow keeps behaving as it did
      storeAggregate("4712");
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("awaitSignature", "4712", "task-3"));
      dummyAdapter.notifyWorkflowEnded(MODULE, PROCESS, workflowEnded("4712", null));
      Assertions
          .assertEquals(
              "ended",
              CancelConfiguration.AGGREGATES.get("4712").getWhatArrived(),
              "nothing is derived where the notification names no workflow");
      Assertions.assertEquals(1, openRecordCount(context, "4712"), "so the record stays open");

      // (b) a record which another BPMS wrote belongs to that BPMS
      storeAggregate("4713");
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("awaitSignature", "4713", "task-4"));
      new org.springframework.transaction.support.TransactionTemplate(
          context.getBean(PlatformTransactionManager.class))
          .executeWithoutResult(
              status -> deliveryLog
                  .record(
                      new TaskDelivery("another-bpms|delivery", "another-bpms", MODULE, PROCESS, "4713", "workflow-of-4713", "awaitApproval", "Activity_Approval", "task-5", "COMPLETION_PENDING", null, null, Instant
                          .now(), null)));
      Assertions.assertEquals(2, openRecordCount(context, "4713"));

      dummyAdapter.notifyWorkflowEnded(MODULE, PROCESS, workflowEnded("4713", "workflow-of-4713"));

      Assertions
          .assertEquals(
              "task-4,ended",
              CancelConfiguration.AGGREGATES.get("4713").getWhatArrived(),
              "only the task this adapter delivered is reported");
      Assertions
          .assertEquals(
              1,
              openRecordCount(context, "4713"),
              "the record of the other BPMS stays open - this end says nothing about it");

    }

  }

  /**
   * The other half of the same mechanism. Nothing ended, but the BPMS no longer has a task.
   * A wake-up of that workflow finds this out.
   */
  @Test
  @DisplayName("A wake-up reports the other tasks the BPMS does not have, and leaves the rest alone")
  public void aWakeUpProbesWhatItStillBelievesIsOpen() throws IOException {

    CancelConfiguration.AGGREGATES.clear();
    CancelWorkflowService.CANCELATIONS_WHICH_FAIL.set(0);

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      final var dummyAdapter = context.getBean("DummyAdapter_DeploymentService_test", DummyDeploymentService.class);

      storeAggregate("4715");
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("awaitSignature", "4715", "task-7"));
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("awaitApproval", "4715", "task-8"));
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("awaitDelivery", "4715", "task-9"));
      Assertions.assertEquals(3, openRecordCount(context, "4715"));

      // task-9 is the job being worked on. Of the other two, the BPMS has one and not the
      // other. Here it never answers that it cannot say
      final var probed = new java.util.ArrayList<String>();
      dummyAdapter
          .reportTasksTheBpmsNoLongerHas(
              MODULE,
              PROCESS,
              delivery("awaitDelivery", "4715", "task-9"),
              (
                  workflowId,
                  taskId) -> {
                probed.add(taskId);
                return "task-7".equals(taskId)
                    ? io.vanillabp.integration.adapter.spi.workflowtask.TaskExistence.GONE
                    : io.vanillabp.integration.adapter.spi.workflowtask.TaskExistence.STILL_THERE;
              });

      Assertions
          .assertEquals(
              List.of("task-7", "task-8"),
              probed,
              "the task of the wake-up itself is never probed, and the others come oldest first");
      Assertions
          .assertEquals(
              "task-7",
              CancelConfiguration.AGGREGATES.get("4715").getWhatArrived(),
              "only the task the BPMS does not have reaches the application");
      Assertions
          .assertEquals(
              2,
              openRecordCount(context, "4715"),
              "its record is closed, the two others stay open");

    }

  }

  /**
   * The election an extension uses inside a transaction. It reads the rows and asks no
   * adapter, so it cannot wait for a BPMS.
   */
  @Test
  @DisplayName("The election which never waits answers from the rows and asks no adapter")
  public void theElectionWhichNeverWaitsAsksNoAdapter() throws IOException {

    CancelConfiguration.AGGREGATES.clear();
    CancelConfiguration.WORKFLOW_IDS_THE_ELECTION_PASSED.clear();
    CancelWorkflowService.CANCELATIONS_WHICH_FAIL.set(0);

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      final var dummyAdapter = context.getBean("DummyAdapter_DeploymentService_test", DummyDeploymentService.class);
      final var election = context
          .getBean(io.vanillabp.integration.extension.spi.election.WorkflowElection.class);

      storeAggregate("4720");
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("awaitSignature", "4720", "task-20"));
      final var located = election.recordedLocationOfWorkflow(MODULE, PROCESS, "4720").orElseThrow();
      Assertions.assertEquals(ADAPTER, located.adapterId());
      Assertions.assertEquals("workflow-of-4720", located.workflowId());

      // no row for this one. The adapter would say that it holds the workflow, but it is not asked
      storeAggregate("4721");
      Assertions.assertTrue(election.recordedLocationOfWorkflow(MODULE, PROCESS, "4721").isEmpty());

      Assertions.assertEquals(List.of(), CancelConfiguration.WORKFLOW_IDS_THE_ELECTION_PASSED);

    }

  }

  /**
   * What an extension asks for, and what the election hands to the adapter on the way.
   * Both come from the same row which the delivery record wrote.
   */
  @Test
  @DisplayName("The election carries the workflow id, and an extension gets it back")
  public void theElectionCarriesTheWorkflowId() throws IOException {

    CancelConfiguration.AGGREGATES.clear();
    CancelConfiguration.WORKFLOW_IDS_THE_ELECTION_PASSED.clear();
    CancelWorkflowService.CANCELATIONS_WHICH_FAIL.set(0);

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      final var dummyAdapter = context.getBean("DummyAdapter_DeploymentService_test", DummyDeploymentService.class);
      final var election = context
          .getBean(io.vanillabp.integration.extension.spi.election.WorkflowElection.class);

      // a task was delivered for this workflow, so its record knows what the BPMS calls it
      storeAggregate("4716");
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("awaitSignature", "4716", "task-10"));

      final var located = election.locationOfWorkflow(MODULE, PROCESS, "4716");
      Assertions.assertEquals(ADAPTER, located.adapterId());
      Assertions
          .assertEquals(
              "workflow-of-4716",
              located.workflowId(),
              "the id stands in the same row as the adapter id, so both come back");
      Assertions
          .assertEquals(
              List.of("workflow-of-4716"),
              CancelConfiguration.WORKFLOW_IDS_THE_ELECTION_PASSED,
              "and the adapter saw it while it was asked");

      // the old call still answers its string
      Assertions.assertEquals(ADAPTER, election.adapterIdOfWorkflow(MODULE, PROCESS, "4716"));

      // a workflow which nobody delivered anything for: the adapter id and no workflow id.
      // This is a regular answer
      CancelConfiguration.WORKFLOW_IDS_THE_ELECTION_PASSED.clear();
      storeAggregate("4717");
      final var withoutAnId = election.locationOfWorkflow(MODULE, PROCESS, "4717");
      Assertions.assertEquals(ADAPTER, withoutAnId.adapterId());
      Assertions.assertNull(withoutAnId.workflowId());
      Assertions
          .assertEquals(
              List.of("null"),
              CancelConfiguration.WORKFLOW_IDS_THE_ELECTION_PASSED,
              "the adapter is asked without an id and answers as it always did");

    }

  }

  /**
   * A derived cancellation carries no job of the element. So a value which the method reads
   * from that job is absent. The boot names exactly the methods which read such a value.
   * Otherwise the value would be missing without a word, and the application would find out
   * in production.
   */
  @Test
  @DisplayName("The boot names the methods a derived cancellation cannot fill")
  public void theBootNamesWhatACancelationCannotCarry(
      final io.vanillabp.integration.test.utils.CapturedOutput captured) throws IOException {

    CancelConfiguration.AGGREGATES.clear();

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      // Everything read below is the output of the running test alone. The sentences
      // come from the boot report. The five other tests of this class boot the same
      // application. So a check for an absence over the output of the whole class only
      // holds as long as every one of those boots writes the same report.
      Assertions
          .assertTrue(
              captured.getAllOfThisTest().contains("subscribe to TaskEvent.Event.CANCELED and read values"),
              () -> "the boot has to say what a derived cancellation cannot fill: "
                  + captured.getAllOfThisTest());
      Assertions
          .assertTrue(
              captured.getAllOfThisTest().contains("awaitPayment' reads @TaskParam amount"),
              () -> "the method reading @TaskParam has to be named with what it reads: "
                  + captured.getAllOfThisTest());
      Assertions
          .assertFalse(
              captured.getAllOfThisTest().contains("awaitSignature' reads"),
              () -> "a method which reads nothing of the element is not affected: "
                  + captured.getAllOfThisTest());
      Assertions
          .assertFalse(
              captured.getAllOfThisTest().contains("awaitDelivery' reads"),
              () -> "and neither is one which never asked for the event: "
                  + captured.getAllOfThisTest());

    }

  }

  @Test
  @DisplayName("A handler which throws leaves the record open, and the next end reports the task again")
  public void aHandlerWhichThrowsLeavesTheRecordOpen() throws IOException {

    CancelConfiguration.AGGREGATES.clear();
    CancelWorkflowService.CANCELATIONS_WHICH_FAIL.set(1);

    try (var testApp = buildTestApp(); var context = runTestApplication(testApp)) {

      final var dummyAdapter = context.getBean("DummyAdapter_DeploymentService_test", DummyDeploymentService.class);

      storeAggregate("4714");
      dummyAdapter.invokeTask(MODULE, PROCESS, delivery("awaitSignature", "4714", "task-6"));

      dummyAdapter.notifyWorkflowEnded(MODULE, PROCESS, workflowEnded("4714", "workflow-of-4714"));

      Assertions
          .assertEquals(
              "ended",
              CancelConfiguration.AGGREGATES.get("4714").getWhatArrived(),
              "the handler threw, so nothing of that delivery was written - the end still ran");
      Assertions
          .assertEquals(
              1,
              openRecordCount(context, "4714"),
              "the claim went back with the transaction, so the record is open again");

      dummyAdapter.notifyWorkflowEnded(MODULE, PROCESS, workflowEnded("4714", "workflow-of-4714"));

      Assertions
          .assertEquals(
              "ended,task-6,ended",
              CancelConfiguration.AGGREGATES.get("4714").getWhatArrived(),
              "the second run derives the task again, which is what at-least-once means");
      Assertions.assertEquals(0, openRecordCount(context, "4714"));

    }

  }

}
