package io.vanillabp.integration.test.outbox;

import static io.vanillabp.integration.spi.IdempotentCalls.Guarantee.AT_LEAST_ONCE;
import static io.vanillabp.integration.spi.IdempotentCalls.Guarantee.AT_MOST_ONCE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import javax.sql.DataSource;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import io.vanillabp.bpmsdouble.DummyDeploymentService;
import io.vanillabp.bpmsdouble.DummyTaskWiringSource;
import io.vanillabp.integration.adapter.spi.workflowtask.BpmnTaskSpec;
import io.vanillabp.integration.adapter.spi.workflowtask.TaskInvocationContext;
import io.vanillabp.integration.adapter.spi.workflowtask.WorkflowTaskOutcome;
import io.vanillabp.integration.delivery.JdbcTaskDeliveryLog;
import io.vanillabp.integration.idempotency.SpringIdempotentCalls;
import io.vanillabp.integration.spi.AggregatePersistenceAware;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.spi.SameCallIsRunningException;
import io.vanillabp.integration.test.utils.Await;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.spi.process.ProcessService;
import io.vanillabp.spi.service.BpmnProcess;
import io.vanillabp.spi.service.TaskException;
import io.vanillabp.spi.service.WorkflowService;
import io.vanillabp.spi.service.WorkflowTask;
import lombok.Getter;
import lombok.Setter;

/**
 * {@link IdempotentCalls} on Spring Boot with JPA: in calls of the application, together with the
 * start of a workflow, and in a <code>&#64;WorkflowTask</code> method which runs in a loop.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
@SpringBootTest(
    classes = {
        TestApplication.class, IdempotentCallsTest.Charging.class
    },
    properties = {
        "spring.datasource.url=jdbc:h2:mem:idempotent-calls;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=20000", "vanillabp.workflow-modules.test-module.workflows.ChargeProcess.allow-full-sync-with-bpms=true"
    })
public class IdempotentCallsTest {

  private static final String TABLE = "VANILLABP_IDEMPOTENT_CALL";

  /**
   * The aggregate of the workflow below. It lives in memory, because nothing here looks at how it is
   * stored.
   */
  @Getter
  @Setter
  public static class Order {

    private String id;

    private String payment;

  }

  /**
   * A workflow which charges a card in each round of a loop.
   */
  @WorkflowService(
      workflowAggregateClass = Order.class,
      bpmnProcess = @BpmnProcess(bpmnProcessId = "ChargeProcess"))
  public static class ChargeWorkflow {

    private final IdempotentCalls idempotentCalls;

    final AtomicInteger charges = new AtomicInteger();

    final AtomicBoolean failAfterwards = new AtomicBoolean();

    public ChargeWorkflow(
        final IdempotentCalls idempotentCalls) {

      this.idempotentCalls = idempotentCalls;

    }

    @WorkflowTask(taskDefinition = "bookPayment")
    public void bookPayment(
        final Order order) {

      order
          .setPayment(
              idempotentCalls
                  .once(
                      "book",
                      AT_LEAST_ONCE,
                      () -> {
                        if (BPMN_ERROR.getAndSet(false)) {
                          throw new TaskException("ACCOUNT_CLOSED");
                        }
                        return "booked";
                      },
                      () -> "booked before"));

    }

    @WorkflowTask(taskDefinition = "chargeCard")
    public void chargeCard(
        final Order order) {

      order
          .setPayment(
              idempotentCalls
                  .once(
                      "charge",
                      AT_MOST_ONCE,
                      () -> "charged "
                          + charges.incrementAndGet(),
                      () -> "charged before"));
      if (failAfterwards.getAndSet(false)) {
        throw new IllegalStateException("the task fails after the card was charged");
      }

    }

  }

  /**
   * What the workflow throws as a BPMN error, once.
   */
  static final AtomicBoolean BPMN_ERROR = new AtomicBoolean();

  @TestConfiguration
  static class Charging {

    @Bean
    ChargeWorkflow chargeWorkflow(
        final IdempotentCalls idempotentCalls) {

      return new ChargeWorkflow(idempotentCalls);

    }

    @Bean
    Map<String, Order> orders() {

      return new ConcurrentHashMap<>();

    }

    @Bean
    AggregatePersistenceAware<Order> orderPersistence(
        @Qualifier("orders") final Map<String, Order> orders) {

      return new AggregatePersistenceAware<>() {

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
          return order.getId();
        }

        @Override
        public Order save(
            final Order order) {
          orders.put(order.getId(), order);
          return order;
        }

        @Override
        public Order loadById(
            final Object id) {
          return orders.get(id);
        }

      };

    }

    @Bean
    DummyTaskWiringSource chargeWiring() {

      return (
          adapterId,
          workflowModuleId,
          bpmnProcessId) -> "ChargeProcess".equals(bpmnProcessId)
              ? List
                  .of(
                      new BpmnTaskSpec("Activity_Charge", "chargeCard"),
                      new BpmnTaskSpec("Activity_Book", "bookPayment"))
              : List.of();

    }

  }

  @Autowired
  private IdempotentCalls idempotentCalls;

  @Autowired
  private TransactionTemplate transactionTemplate;

  @Autowired
  private ProcessService<Aggregate> processService;

  @Autowired
  private AggregateRepository repository;

  @Autowired
  private DataSource dataSource;

  @Autowired
  private JdbcTaskDeliveryLog deliveryLog;

  @Autowired
  private DummyDeploymentService dummyAdapter;

  @Autowired
  private ChargeWorkflow workflow;

  @Autowired
  @Qualifier("orders")
  private Map<String, Order> orders;

  private JdbcTemplate jdbc;

  @BeforeEach
  public void emptyTheTable() {

    jdbc = new JdbcTemplate(dataSource);
    jdbc.update("DELETE FROM "
        + TABLE);
    workflow.charges.set(0);

  }

  private int reservations() {

    return jdbc.queryForObject("SELECT COUNT(*) FROM "
        + TABLE, Integer.class);

  }

  private String startOnce(
      final String key) {

    return transactionTemplate
        .execute(status -> idempotentCalls
            .onceForKey(
                key,
                AT_LEAST_ONCE,
                () -> {
                  final var aggregate = new Aggregate();
                  aggregate.setContent(key);
                  return "started "
                      + processService.startWorkflow(aggregate).getContent();
                },
                () -> "started before"));

  }

  private long aggregatesWith(
      final String content) {

    return repository
        .findAll()
        .stream()
        .filter(aggregate -> content.equals(aggregate.getContent()))
        .count();

  }

  @Test
  @DisplayName("A repeated call of an API starts one workflow")
  public void aRepeatedCallStartsOneWorkflow() {

    assertEquals("started request-1", startOnce("request-1"));
    assertEquals("started before", startOnce("request-1"));

    assertEquals(1, aggregatesWith("request-1"));

  }

  @Test
  @DisplayName("The reservation rolls back with the work")
  public void theReservationRollsBackWithTheWork() {

    assertThrows(UnsupportedOperationException.class, () -> transactionTemplate.executeWithoutResult(status -> {
      assertTrue(idempotentCalls.firstTimeForKey("request-2", AT_LEAST_ONCE));
      throw new UnsupportedOperationException();
    }));
    assertEquals(0, reservations());

    assertEquals("started request-2", startOnce("request-2"));

  }

  @Test
  @DisplayName("AT_MOST_ONCE is reserved outside of the running transaction and survives its rollback")
  public void aTransactionOfItsOwn() {

    transactionTemplate.executeWithoutResult(status -> {
      assertTrue(idempotentCalls.firstTimeForKey("card", AT_MOST_ONCE));
      status.setRollbackOnly();
    });

    assertFalse(idempotentCalls.firstTimeForKey("card", AT_MOST_ONCE), "no transaction is needed either");
    assertEquals(1, reservations());

  }

  @Test
  @DisplayName("Of two callers at the same time one wins, and the other one rolls back")
  public void twoCallersAtTheSameTime() throws Exception {

    final var second = transactionTemplate.execute(status -> {
      assertTrue(idempotentCalls.firstTimeForKey("request-3", AT_LEAST_ONCE));
      final var caller = CompletableFuture.supplyAsync(
          () -> assertThrows(SameCallIsRunningException.class, () -> startOnce("request-3")));
      // the second insert has to wait for this transaction before it ends. After the commit, the
      // second caller would read the key and answer as a repetition
      Await
          .until(
              () -> CompletableFuture
                  .supplyAsync(
                      () -> jdbc
                          .queryForObject(
                              """
                                  SELECT COUNT(*) FROM INFORMATION_SCHEMA.SESSIONS \
                                  WHERE EXECUTING_STATEMENT LIKE 'INSERT INTO VANILLABP_IDEMPOTENT%'""",
                              Integer.class))
                  .join() > 0,
              "the second caller waits for the first one");
      return caller;
    });

    second.get();
    assertEquals(1, reservations());
    assertEquals(0, aggregatesWith("request-3"), "the work of the loser never ran");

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
  public void theRetention() {

    idempotentCalls.firstTimeForKey("old", AT_MOST_ONCE);
    idempotentCalls.firstTimeForKey("young", AT_MOST_ONCE);
    // as VanillaBP builds it. A task comes back late, so its key is kept longer
    idempotentCalls.firstTimeForKey("vanillabp|task", AT_MOST_ONCE);
    idempotentCalls.firstTimeForKey("vanillabp|task of last month", AT_MOST_ONCE);
    jdbc.update(
        "UPDATE %s SET RECORDED_AT = DATEADD(HOUR, -30, RECORDED_AT) WHERE CALL_KEY IN ('old', 'vanillabp|task')"
            .formatted(TABLE));

    jdbc
        .update(
            "UPDATE %s SET RECORDED_AT = DATEADD(DAY, -31, RECORDED_AT) WHERE CALL_KEY LIKE '%%month'"
                .formatted(TABLE));

    deliveryLog.getRetentionCleanup().cleanUpWhereSomethingWasRecorded();

    assertEquals(List.of("vanillabp|task", "young"), jdbc.queryForList("SELECT CALL_KEY FROM "
        + TABLE
        + " ORDER BY CALL_KEY", String.class));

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

    return dummyAdapter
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
    order.setId("4711");
    orders.put("4711", order);

    workflow.failAfterwards.set(true);
    assertThrows(IllegalStateException.class, () -> deliver("4711", "job-of-round-1"));
    assertEquals(1, workflow.charges.get());

    deliver("4711", "job-of-round-1");
    assertEquals(1, workflow.charges.get(), "the retry must not charge the card again");
    assertEquals("charged before", orders.get("4711").getPayment());

    deliver("4711", "job-of-round-2");
    assertEquals(2, workflow.charges.get(), "the second round is a new call");

  }

  @Test
  @DisplayName("The bean for the injection is the one of the only database")
  public void theBean() {

    assertTrue(idempotentCalls instanceof SpringIdempotentCalls);

  }

  @Test
  @DisplayName("A BPMN error commits, and the key of the work which raised it does not stay")
  public void aBpmnErrorOutOfTheWork() {

    final var order = new Order();
    order.setId("4712");
    orders.put("4712", order);

    BPMN_ERROR.set(true);
    assertEquals(WorkflowTaskOutcome.Kind.BPMN_ERROR, deliver("4712", "bookPayment", "job-1").kind());
    assertEquals(0, reservations());

    // the BPMS did not hear of the commit and delivers the job again
    assertEquals(WorkflowTaskOutcome.Kind.COMPLETED, deliver("4712", "bookPayment", "job-1").kind());
    assertEquals("booked", orders.get("4712").getPayment());

  }

  @Test
  @DisplayName("An API which catches the failure of the work and commits can do the work later")
  public void anApiCatchesTheFailure() {

    final var answer = transactionTemplate.execute(status -> {
      try {
        return idempotentCalls.onceForKey("request-5", AT_LEAST_ONCE, () -> {
          throw new UnsupportedOperationException();
        }, () -> "started before");
      } catch (final UnsupportedOperationException e) {
        return "try again";
      }
    });
    assertEquals("try again", answer);

    assertEquals("started request-5", startOnce("request-5"));

  }

}
