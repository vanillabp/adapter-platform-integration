package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import javax.sql.DataSource;

import org.jboss.logmanager.formatters.PatternFormatter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.arc.Arc;
import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.adapter.migration.jdbc.JdbcSchema;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.test.Aggregate;
import io.vanillabp.integration.test.AggregatePersistence;
import io.vanillabp.integration.test.RecordingPhaseTwoListener;
import io.vanillabp.integration.test.WorkflowService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.enterprise.inject.Any;
import jakarta.inject.Inject;

/**
 * An application which never injects {@link IdempotentCalls} starts as before: no bean, no table, no
 * line in the log.
 */
@ExtendWith(SuppressOutputExtension.class)
public class AnApplicationWithoutIdempotentCallsTest {

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("application.yaml")
          .addClass(Aggregate.class)
          .addClass(AggregatePersistence.class)
          .addClass(WorkflowService.class)
          .addClass(RecordingPhaseTwoListener.class)
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"))
      .overrideRuntimeConfigKey("quarkus.datasource.jdbc.url", "jdbc:h2:mem:without-idempotent-calls;DB_CLOSE_DELAY=-1")
      .setLogRecordPredicate(record -> true)
      .assertLogRecords(records -> {
        final var formatter = new PatternFormatter("%s");
        final var logged = records
            .stream()
            .map(formatter::format)
            .toList();
        assertFalse(logged.isEmpty(), "the records of the start have to be there, or this proves nothing");
        assertTrue(
            logged
                .stream()
                .noneMatch(line -> line.contains("IdempotentCalls") || line.contains("VANILLABP_IDEMPOTENT_CALL")),
            () -> logged
                .stream()
                .filter(line -> line.contains("Idempotent") || line.contains("IDEMPOTENT"))
                .toList()
                .toString());
      });

  @Inject
  DataSource dataSource;

  @Test
  @DisplayName("Nobody injects the bean: Quarkus removed it, and no table is created")
  public void nobodyInjectsTheBean() throws Exception {

    assertTrue(
        Arc
            .container()
            .beanManager()
            .getBeans(IdempotentCalls.class, Any.Literal.INSTANCE)
            .isEmpty());
    try (var connection = dataSource.getConnection()) {
      assertTrue(JdbcSchema.tableExists(connection, "VANILLABP_TASK_DELIVERY"));
      assertFalse(JdbcSchema.tableExists(connection, "VANILLABP_IDEMPOTENT_CALL"));
    }

  }

}
