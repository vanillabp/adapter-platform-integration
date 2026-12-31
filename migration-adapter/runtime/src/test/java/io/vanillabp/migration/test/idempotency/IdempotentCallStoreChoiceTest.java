package io.vanillabp.migration.test.idempotency;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.EnumSet;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties;
import io.vanillabp.integration.adapter.migration.config.IdempotencyProperties.Store;
import io.vanillabp.integration.adapter.migration.config.PhaseTwoOutboxProperties;
import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStoreChoice;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Which store an application gets, and what the section <code>vanillabp.idempotency</code> refuses.
 */
@ExtendWith(SuppressOutputExtension.class)
public class IdempotentCallStoreChoiceTest {

  private static final Set<Store> BOTH = EnumSet.allOf(Store.class);

  private static String refused(
      final Store configured,
      final Set<Store> available) {

    return assertThrows(IllegalStateException.class, () -> IdempotentCallStoreChoice.of(configured, available))
        .getMessage();

  }

  @Test
  @DisplayName("One database needs no key, and two databases need the choice of the application")
  public void theChoice() {

    assertEquals(Store.MONGO, IdempotentCallStoreChoice.of(null, Set.of(Store.MONGO)));
    assertEquals(Store.JDBC, IdempotentCallStoreChoice.of(Store.JDBC, BOTH));

    final var twoDatabases = refused(null, BOTH);
    assertTrue(twoDatabases.contains("set 'vanillabp.idempotency.default-store' to 'jdbc' or 'mongo'"), twoDatabases);

    final var none = refused(null, Set.of());
    assertTrue(none.contains("data source"), none);

  }

  @Test
  @DisplayName("A key which names a store the application does not have ends the start")
  public void aStoreWhichIsNotThere() {

    assertDoesNotThrow(() -> IdempotentCallStoreChoice.validate(null, Set.of()));
    final var message = assertThrows(
        IllegalStateException.class,
        () -> IdempotentCallStoreChoice.validate(Store.MONGO, Set.of(Store.JDBC)))
        .getMessage();
    assertTrue(message.contains("'vanillabp.idempotency.default-store' is 'mongo'"), message);
    assertTrue(message.contains("Remove the key"), message);
    assertTrue(refused(Store.MONGO, Set.of()).contains("data source"));

  }

  @Test
  @DisplayName("The section has defaults, and refuses what cannot work")
  public void theSection() {

    final var section = new IdempotencyProperties();
    section.setRetention(null);
    section.validate();
    assertEquals(Duration.ofHours(24), section.getRetention());
    assertEquals("VANILLABP_IDEMPOTENT_CALL", section.getTable());
    assertEquals("vanillabp-idempotent-calls", section.getCollection());

    section.setRetention(Duration.ofHours(-1));
    assertTrue(
        assertThrows(IllegalStateException.class, section::validate).getMessage()
            .contains("'vanillabp.idempotency.retention' is 'PT-1H'"));

    section.setRetention(Duration.ZERO);
    section.setTaskRetention(Duration.ofDays(-1));
    assertTrue(
        assertThrows(IllegalStateException.class, section::validate).getMessage()
            .contains("'vanillabp.idempotency.task-retention' is 'PT-24H'"));
    section.setTaskRetention(null);
    section.validate();
    assertEquals(Duration.ofDays(30), section.getTaskRetention());
    section.setTable(" ");
    assertTrue(
        assertThrows(IllegalStateException.class, section::validate).getMessage()
            .contains("'vanillabp.idempotency.table' is empty"));

  }

  @Test
  @DisplayName("The keys must not share a table or a collection with another store")
  public void aSharedName() {

    final var section = new IdempotencyProperties();
    section.setTable("vanillabp_task_delivery");
    final var table = assertThrows(
        IllegalStateException.class,
        () -> new PhaseTwoOutboxProperties().validateStoreNamesNextTo(section))
        .getMessage();
    assertTrue(table.contains("vanillabp.idempotency.table"), table);

    section.setTable(IdempotencyProperties.DEFAULT_TABLE);
    section.setCollection(new PhaseTwoOutboxProperties().getMongo().getCollection());
    assertThrows(
        IllegalStateException.class,
        () -> new PhaseTwoOutboxProperties().validateStoreNamesNextTo(section));

  }

}
