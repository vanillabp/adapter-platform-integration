package io.vanillabp.integration.test.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.vanillabp.integration.adapter.migration.idempotency.IdempotentCallStoreChoice;
import io.vanillabp.integration.adapter.migration.jdbc.JdbcSchema;
import io.vanillabp.integration.spi.IdempotentCalls;
import io.vanillabp.integration.spi.IdempotentCalls.Guarantee;
import io.vanillabp.integration.test.utils.CapturedOutput;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * An application which never injects {@link IdempotentCalls} starts as before: no bean, no table, no
 * line in the log. Next to it, what an application gets which does inject it.
 */
@ExtendWith(SuppressOutputExtension.class)
@SuppressOutputExtension.SuppressBackgroundOutput
public class AnApplicationWithoutIdempotentCallsTest {

  private static final String TABLE = "VANILLABP_IDEMPOTENT_CALL";

  /**
   * What the application injects somewhere.
   */
  record Injected(IdempotentCalls calls) {
  }

  @Configuration
  static class AnInjection {

    @Bean
    Injected injected(
        final IdempotentCalls idempotentCalls) {

      return new Injected(idempotentCalls);

    }

  }

  @Configuration
  static class ABeanOfTheApplication {

    static final IdempotentCalls OWN = new IdempotentCalls() {

      @Override
      public boolean firstTimeForKey(
          final String key,
          final Guarantee guarantee) {
        return true;
      }

      @Override
      public String keyOf(
          final String name) {
        return name;
      }

    };

    @Bean
    IdempotentCalls own() {

      return OWN;

    }

  }

  private static ConfigurableApplicationContext run(
      final String database,
      final List<Class<?>> configurations,
      final String... arguments) {

    final var sources = new ArrayList<Class<?>>(configurations);
    sources.add(TestApplication.class);
    return new SpringApplicationBuilder(sources.toArray(Class<?>[]::new))
        .web(WebApplicationType.NONE)
        .run(
            Stream
                .concat(
                    Stream.of("--spring.datasource.url=jdbc:h2:mem:%s;DB_CLOSE_DELAY=-1".formatted(database)),
                    Stream.of(arguments))
                .toArray(String[]::new));

  }

  private static boolean tableExists(
      final ConfigurableApplicationContext context) throws Exception {

    try (var connection = context.getBean(DataSource.class).getConnection()) {
      return JdbcSchema.tableExists(connection, TABLE);
    }

  }

  @Test
  @DisplayName("Nobody injects the bean: no bean is built, no table is created, nothing is said")
  public void nobodyInjectsTheBean(
      final CapturedOutput output) throws Exception {

    // the output of the other applications of this class is in there too
    final var before = output.getAll().length();
    try (var context = run("nobody-injects-it", List.of())) {

      assertFalse(context.getBeanFactory().containsSingleton(IdempotentCallStoreChoice.JDBC_BEAN));
      assertFalse(context.getBeanFactory().containsSingleton("vanillaBpIdempotentCalls"));
      assertFalse(tableExists(context));

    }
    final var logged = output
        .getAll()
        .substring(before);
    assertTrue(logged.contains("VANILLABP_TASK_DELIVERY"), "the start has to be there, or this proves nothing");
    assertFalse(logged.contains("(IdempotentCalls)"), logged);
    assertFalse(logged.contains(TABLE), logged);

  }

  @Test
  @DisplayName("Somebody injects the bean: the table is there after the start, and one line says so")
  public void somebodyInjectsTheBean(
      final CapturedOutput output) throws Exception {

    final var before = output.getAll().length();
    try (var context = run("somebody-injects-it", List.of(AnInjection.class))) {
      assertTrue(tableExists(context));
    }
    assertEquals(
        1,
        output
            .getAll()
            .substring(before)
            .lines()
            .filter(line -> line.contains("recognised by their key in table '%s'".formatted(TABLE)))
            .count());

  }

  @Test
  @DisplayName("A bean which is only looked up later gets ready with its first call")
  public void aBeanWhichIsLookedUpLater() throws Exception {

    try (var context = run("looked-up-later", List.of())) {
      final var calls = context.getBean(IdempotentCalls.class);
      assertTrue(calls.firstTimeForKey("key", Guarantee.AT_MOST_ONCE));
      assertFalse(calls.firstTimeForKey("key", Guarantee.AT_MOST_ONCE));
      assertTrue(tableExists(context));
    }

  }

  @Test
  @DisplayName("The application manages its schema: a missing table is reported with its DDL, and the start goes on")
  public void theTableIsMissing(
      final CapturedOutput output) throws Exception {

    // the first start creates the other tables
    run("schema-of-the-application", List.of()).close();

    try (var context = run(
        "schema-of-the-application",
        List.of(AnInjection.class),
        "--vanillabp.outbox.create-schema=false")) {

      assertTrue(output.getAll().contains("CREATE TABLE "
          + TABLE), output.getAll());
      final var calls = context.getBean(Injected.class).calls();
      final var refused = assertThrows(
          IllegalStateException.class,
          () -> calls.firstTimeForKey("key", Guarantee.AT_MOST_ONCE));
      assertTrue(refused.getMessage().contains("CREATE TABLE "
          + TABLE), refused.getMessage());

    }

  }

  @Test
  @DisplayName("A bean of the application replaces the one of VanillaBP")
  public void aBeanOfTheApplication() {

    try (var context = run("bean-of-the-application", List.of(AnInjection.class, ABeanOfTheApplication.class))) {
      assertEquals(ABeanOfTheApplication.OWN, context.getBean(Injected.class).calls());
      assertFalse(context.containsBean(IdempotentCallStoreChoice.JDBC_BEAN));
    }

  }

  @Test
  @DisplayName("A chosen store which is not there ends the start, also where nobody injects the bean")
  public void aStoreWhichIsNotThere() {

    final var failure = assertThrows(
        RuntimeException.class,
        () -> run("no-such-store", List.of(), "--vanillabp.idempotency.default-store=mongo").close());

    assertNotNull(failure.getMessage());
    assertTrue(failure.getMessage().contains("vanillabp.idempotency.default-store"), failure.getMessage());

  }

}
