package io.vanillabp.integration.it;

import static io.vanillabp.integration.spi.IdempotentCalls.Guarantee.AT_LEAST_ONCE;
import static io.vanillabp.integration.spi.IdempotentCalls.Guarantee.AT_MOST_ONCE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.bpmsdouble.DummyDeploymentService;
import io.vanillabp.bpmsdouble.DummyTaskWiringSource;
import io.vanillabp.integration.adapter.spi.AdapterDeploymentService;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskOutcome;
import io.vanillabp.integration.runtime.delivery.JdbcTaskDeliveryLog;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.spi.SameCallIsRunningException;
import io.vanillabp.integration.test.Aggregate;
import io.vanillabp.integration.test.AggregatePersistence;
import io.vanillabp.integration.test.RecordingPhaseTwoListener;
import io.vanillabp.integration.test.WorkflowService;
import io.vanillabp.integration.test.utils.Await;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.outbox.PhaseTwoOutboxReader;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.TaskException;
import io.vanillabp.spi.service.WorkflowTask;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Any;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;

/**
 * {@link IdempotentCalls} on Quarkus with a relational database: in calls of the application,
 * together with the start of a workflow, and in a <code>&#64;WorkflowTask</code> method which runs
 * in a loop.
 */
@ExtendWith(SuppressOutputExtension.class)
public class IdempotentCallsTest {

  private static final String TABLE = "VANILLABP_IDEMPOTENT_CALL";

  private static final String DATABASE = "jdbc:h2:mem:idempotent-calls-it;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=20000";

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("application.yaml")
          .addClass(Aggregate.class)
          .addClass(AggregatePersistence.class)
          .addClass(WorkflowService.class)
          .addClass(RecordingPhaseTwoListener.class)
          .addAsResource(new StringAsset("not parsed"), "test-module/processes/dummy/ChargeProcess.bpmn")
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"))
      .overrideRuntimeConfigKey("quarkus.datasource.jdbc.url", DATABASE)
      // nothing of this test needs a dispatch, and an entry has to be there to be counted
      .overrideRuntimeConfigKey("vanillabp.outbox.poll-interval", "PT1H")
      .overrideRuntimeConfigKey(
          "vanillabp.workflow-modules.test-module.workflows.ChargeProcess.allow-full-sync-with-bpms", "true");

  /**
   * The aggregate of the workflow below.
   */
  public static class Order {

    public String id;

    public String payment;

    public String getId() {
      return id;
    }

    public String getPayment() {
      return payment;
    }

  }

  @ApplicationScoped
  public static class Orders implements AggregatePersistenceAware<Order> {

    private final Map<String, Order> orders = new ConcurrentHashMap<>();

    @Override
    public Class<Order> getAggregateClass() {
      return Order.class;
    }

    @Override
    public Class<?> getAggregateIdType() {
      return String.class;
    }

    @Override
    public Object getAggregateId(
        final Order order) {
      return order.id;
    }

    @Override
    public Order save(
        final Order order) {
      orders.put(order.id, order);
      return order;
    }

    @Override
    public Order loadById(
        final Object id) {
      return orders.get(id);
    }

  }

  /**
   * A workflow which charges a card in each round of a loop.
   */
  @ApplicationScoped
  @io.vanillabp.spi.service.WorkflowService(
      workflowAggregateClass = Order.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = "ChargeProcess"))
  public static class ChargeWorkflow {

    static final AtomicInteger CHARGES = new AtomicInteger();

    static final AtomicBoolean FAIL_AFTERWARDS = new AtomicBoolean();

    static final AtomicBoolean BPMN_ERROR = new AtomicBoolean();

    @Inject
    IdempotentCalls idempotentCalls;

    @WorkflowTask
    public void bookPayment(
        final Order order) {

      order.payment = idempotentCalls
          .once(
              "book",
              AT_LEAST_ONCE,
              () -> {
                if (BPMN_ERROR.getAndSet(false)) {
                  throw new TaskException("ACCOUNT_CLOSED");
                }
                return "booked";
              },
              () -> "booked before");

    }

    @WorkflowTask
    public void chargeCard(
        final Order order) {

      order.payment = idempotentCalls
          .once(
              "charge",
              AT_MOST_ONCE,
              () -> "charged "
                  + CHARGES.incrementAndGet(),
              () -> "charged before");
      if (FAIL_AFTERWARDS.getAndSet(false)) {
        throw new IllegalStateException("the task fails after the card was charged");
      }

    }

  }

  @ApplicationScoped
  public static class ChargeWiring implements DummyTaskWiringSource {

    @Override
    public Collection<BpmnTaskSpec> tasksOf(
        final String adapterId,
        final String workflowModuleId,
        final String bpmnProcessId) {

      return "ChargeProcess".equals(bpmnProcessId)
          ? List
              .of(
                  new BpmnTaskSpec("Activity_Charge", "chargeCard"),
                  new BpmnTaskSpec("Activity_Book", "bookPayment"))
          : List.of();

    }

  }

  @Inject
  IdempotentCalls idempotentCalls;

  @Inject
  WorkflowService workflowService;

  @Inject
  Orders orders;

  @Inject
  DataSource dataSource;

  @Inject
  JdbcTaskDeliveryLog deliveryLog;

  @Inject
  @Any
  Instance<List<AdapterDeploymentService<Object, Object>>> deploymentServices;

  @BeforeEach
  public void emptyTheTable() throws SQLException {

    update("DELETE FROM "
        + TABLE);
    ChargeWorkflow.CHARGES.set(0);

  }

  private void update(
      final String sql) throws SQLException {

    try (var connection = dataSource.getConnection(); var statement = connection.createStatement()) {
      statement.executeUpdate(sql);
    }

  }

  private int count(
      final String fromAndWhere) {

    try (var connection = dataSource.getConnection(); var statement = connection.createStatement(); var rows = statement
        .executeQuery("SELECT COUNT(*) FROM "
            + fromAndWhere)) {
      rows.next();
      return rows.getInt(1);
    } catch (final SQLException e) {
      throw new IllegalStateException(e);
    }

  }

  private String startOnce(
      final String key) {

    return QuarkusTransaction
        .requiringNew()
        .call(() -> idempotentCalls
            .onceForKey(
                key,
                AT_LEAST_ONCE,
                () -> "started "
                    + workflowService.startWorkflow(key).getContent(),
                () -> "started before"));

  }

  @Test
  @DisplayName("A repeated call of an API plans one start of a workflow")
  public void aRepeatedCallStartsOneWorkflow() {

    final var before = PhaseTwoOutboxReader.ofTheVanillaBpOutbox(dataSource).entries().size();

    assertEquals("started request-1", startOnce("request-1"));
    assertEquals("started before", startOnce("request-1"));

    assertEquals(before + 1, PhaseTwoOutboxReader.ofTheVanillaBpOutbox(dataSource).entries().size());

  }

  @Test
  @DisplayName("The reservation rolls back with the work, and one of its own does not")
  public void theRollback() {

    assertThrows(UnsupportedOperationException.class, () -> QuarkusTransaction.requiringNew().run(() -> {
      assertTrue(idempotentCalls.firstTimeForKey("running", AT_LEAST_ONCE));
      assertTrue(idempotentCalls.firstTimeForKey("own", AT_MOST_ONCE));
      throw new UnsupportedOperationException();
    }));

    assertEquals(1, count(TABLE));
    assertFalse(idempotentCalls.firstTimeForKey("own", AT_MOST_ONCE), "no transaction is needed either");
    assertEquals("started running", startOnce("running"));

  }

  @Test
  @DisplayName("Of two callers at the same time one wins, and the other one rolls back")
  public void twoCallersAtTheSameTime() throws Exception {

    final var second = QuarkusTransaction.requiringNew().call(() -> {
      assertTrue(idempotentCalls.firstTimeForKey("request-3", AT_LEAST_ONCE));
      final var caller = CompletableFuture.supplyAsync(
          () -> assertThrows(SameCallIsRunningException.class, () -> startOnce("request-3")));
      // the second insert has to wait for this transaction before it ends. After the commit, the
      // second caller would read the key and answer as a repetition
      Await
          .until(
              () -> CompletableFuture
                  .supplyAsync(
                      () -> count(
                          "INFORMATION_SCHEMA.SESSIONS WHERE EXECUTING_STATEMENT LIKE 'INSERT INTO VANILLABP_IDEMPOTENT%'"))
                  .join() > 0,
              "the second caller waits for the first one");
      return caller;
    });

    second.get();
    assertEquals(1, count(TABLE));

  }

  @Test
  @DisplayName("Without a transaction the call fails and says what to do")
  public void withoutATransaction() {

    final var message = assertThrows(
        IllegalStateException.class,
        () -> idempotentCalls.firstTimeForKey("request-4", AT_LEAST_ONCE))
        .getMessage();

    assertTrue(message.contains("No transaction is active!"), message);
    assertTrue(message.contains("@Transactional"), message);

  }

  @Test
  @DisplayName("The retention removes an old reservation, by the cleanup of the delivery log")
  public void theRetention() throws SQLException {

    idempotentCalls.firstTimeForKey("old", AT_MOST_ONCE);
    idempotentCalls.firstTimeForKey("young", AT_MOST_ONCE);
    // as VanillaBP builds it. A task comes back late, so its key is kept longer
    idempotentCalls.firstTimeForKey("vanillabp|task", AT_MOST_ONCE);
    idempotentCalls.firstTimeForKey("vanillabp|task of last month", AT_MOST_ONCE);
    update("UPDATE %s SET RECORDED_AT = DATEADD(HOUR, -30, RECORDED_AT) WHERE CALL_KEY IN ('old', 'vanillabp|task')"
        .formatted(TABLE));

    update(
        "UPDATE %s SET RECORDED_AT = DATEADD(DAY, -31, RECORDED_AT) WHERE CALL_KEY LIKE '%%month'"
            .formatted(TABLE));

    deliveryLog.getRetentionCleanup().cleanUpWhereSomethingWasRecorded();

    assertEquals(2, count(TABLE));
    assertEquals(2, count(TABLE
        + " WHERE CALL_KEY IN ('vanillabp|task', 'young')"));

  }

  /**
   * One delivery of an engine which runs in the application. It reports no delivery id, so the
   * delivery log answers nothing, but it names the job which runs the task.
   */
  private void deliver(
      final String aggregateId,
      final String job) {

    deliver(aggregateId, "chargeCard", job);

  }

  private WorkflowTaskOutcome deliver(
      final String aggregateId,
      final String taskDefinition,
      final String job) {

    return deploymentServices
        .stream()
        .filter(java.util.Objects::nonNull)
        .flatMap(List::stream)
        .filter(DummyDeploymentService.class::isInstance)
        .map(DummyDeploymentService.class::cast)
        .findFirst()
        .orElseThrow()
        .invokeTask(
            "test-module",
            "ChargeProcess",
            new TaskInvocationContext() {

              @Override
              public String getAdapterId() {
                return "test";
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
              public String getRepetitionId() {
                return job;
              }

            });

  }

  @Test
  @DisplayName("A loop: two rounds charge twice, and a retry of one round charges once")
  public void aLoop() {

    final var order = new Order();
    order.id = "4711";
    orders.save(order);

    ChargeWorkflow.FAIL_AFTERWARDS.set(true);
    assertThrows(IllegalStateException.class, () -> deliver("4711", "job-of-round-1"));
    assertEquals(1, ChargeWorkflow.CHARGES.get());

    deliver("4711", "job-of-round-1");
    assertEquals(1, ChargeWorkflow.CHARGES.get(), "the retry must not charge the card again");
    assertEquals("charged before", orders.loadById("4711").payment);

    deliver("4711", "job-of-round-2");
    assertEquals(2, ChargeWorkflow.CHARGES.get(), "the second round is a new call");

  }

  @Test
  @DisplayName("A BPMN error commits, and the key of the work which raised it does not stay")
  public void aBpmnErrorOutOfTheWork() {

    final var order = new Order();
    order.id = "4712";
    orders.save(order);

    ChargeWorkflow.BPMN_ERROR.set(true);
    assertEquals(WorkflowTaskOutcome.Kind.BPMN_ERROR, deliver("4712", "bookPayment", "job-1").kind());
    assertEquals(0, count(TABLE));

    // the BPMS did not hear of the commit and delivers the job again
    assertEquals(WorkflowTaskOutcome.Kind.COMPLETED, deliver("4712", "bookPayment", "job-1").kind());
    assertEquals("booked", orders.loadById("4712").payment);

  }

}
