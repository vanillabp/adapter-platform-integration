package io.vanillabp.integration.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.logging.Level;

import org.jboss.logmanager.formatters.PatternFormatter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.RegisterExtension;

import io.quarkus.test.QuarkusExtensionTest;
import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.adapter.migration.delivery.JdbcConnectionAccess;
import io.vanillabp.integration.adapter.migration.delivery.JdbcTaskDeliveryStore;
import io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoOutboxDispatcher;
import io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoOutboxStore;
import io.vanillabp.integration.adapter.migration.outbox.JdbcPhaseTwoPayloadStore;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.spi.IdempotentCalls.Guarantee;
import io.vanillabp.integration.test.Aggregate;
import io.vanillabp.integration.test.AggregatePersistence;
import io.vanillabp.integration.test.RecordingPhaseTwoListener;
import io.vanillabp.integration.test.WorkflowService;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import jakarta.inject.Inject;

/**
 * An application which manages its schema and did not create the table yet. The other tables come
 * from its own script. The start goes on and shows the DDL, and the first call fails.
 */
@ExtendWith(SuppressOutputExtension.class)
public class IdempotentCallsWithoutTheirTableTest {

  private static final String DATABASE = "jdbc:h2:file:%s/%s"
      .formatted(Path.of("target").toAbsolutePath(), "idempotent-calls-"
          + UUID.randomUUID());

  /**
   * Stands for the migration tool of the application, before it knew the new table.
   */
  private static void createTheOtherTables() {

    final JdbcConnectionAccess connections = () -> DriverManager.getConnection(DATABASE);
    final var outbox = JdbcPhaseTwoOutboxStore.DEFAULT_TABLE_NAME;
    new JdbcPhaseTwoOutboxDispatcher(
        connections, new PhaseTwoOutboxProperties(), outbox, new JdbcPhaseTwoPayloadStore(connections, JdbcPhaseTwoPayloadStore.DEFAULT_TABLE_NAME, JdbcPhaseTwoOutboxStore
            .entriesNamingTheirPayload(outbox)), () -> null, () -> null, "schema of the application")
        .prepareSchema();
    new JdbcTaskDeliveryStore(connections, JdbcTaskDeliveryStore.DEFAULT_TABLE_NAME).createSchemaIfNotExists();

  }

  @RegisterExtension
  static final QuarkusExtensionTest extensionTest = new QuarkusExtensionTest()
      .withApplicationRoot(jar -> jar
          .addAsResource("application.yaml")
          .addClass(Aggregate.class)
          .addClass(AggregatePersistence.class)
          .addClass(WorkflowService.class)
          .addClass(RecordingPhaseTwoListener.class)
          .addAsResource("workflow-module-descriptor/workflow-module", "META-INF/workflow-module"))
      .setBeforeAllCustomizer(IdempotentCallsWithoutTheirTableTest::createTheOtherTables)
      .overrideRuntimeConfigKey("quarkus.datasource.jdbc.url", DATABASE)
      .overrideRuntimeConfigKey("vanillabp.outbox.create-schema", "false")
      .overrideRuntimeConfigKey("vanillabp.idempotency.retention", "PT2H")
      .setLogRecordPredicate(record -> record.getLevel().intValue() >= Level.INFO.intValue())
      .assertLogRecords(records -> {
        final var formatter = new PatternFormatter("%s");
        assertEquals(
            1,
            records
                .stream()
                .filter(record -> record.getLevel().intValue() >= Level.WARNING.intValue())
                .map(formatter::format)
                .filter(line -> line.contains("CREATE TABLE VANILLABP_IDEMPOTENT_CALL"))
                .count());
        assertEquals(
            1,
            records
                .stream()
                .map(formatter::format)
                .filter(line -> line.contains("A key of the application is kept for PT2H"))
                .count());
      });

  @Inject
  IdempotentCalls idempotentCalls;

  @Test
  @DisplayName("The start shows the DDL, and the first call fails with it")
  public void theFirstCallFails() {

    final var message = assertThrows(
        IllegalStateException.class,
        () -> idempotentCalls.firstTimeForKey("key", Guarantee.AT_MOST_ONCE))
        .getMessage();
    assertTrue(message.contains("CREATE TABLE VANILLABP_IDEMPOTENT_CALL"), message);

  }

}
