package io.vanillabp.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import io.vanillabp.integration.test.utils.ContainerImages;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;
import io.vanillabp.integration.test.utils.schema.ChangelogDescription;

/**
 * Applies the SQL generated for PostgreSQL to a real PostgreSQL, the way Flyway would: statement
 * by statement, without Liquibase. PostgreSQL is the second of the two databases this module
 * promises. This test proves that the server accepts a generated file, and not only that the file
 * looks right.
 */
// This extension comes FIRST on purpose. JUnit registers declarative extensions in the
// order they are written. The Testcontainers extension starts the container in its own
// beforeAll. In the other order, the Docker client had already logged 2208 debug lines to
// the real stdout before anything could capture them. A green build then carried the
// whole conversation with the Docker daemon.
@ExtendWith(SuppressOutputExtension.class)
@Testcontainers
public class GeneratedSqlOnPostgresIT {

  @Container
  @SuppressWarnings("resource")
  static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName
      .parse(ContainerImages.POSTGRESQL));

  /**
   * The versions whose statements the artifact ships, in the order in which Flyway applies them.
   */
  private static final List<String> VERSIONS = List.of("2.0.0", "2.1.0");

  /**
   * The generated file of one version as it is in the artifact. An application gets the copy inside the JAR, so
   * this test reads that copy.
   */
  private static String generatedSql(
      final String version) throws Exception {

    final var path = Path
        .of(
            System.getProperty("vanillabp.schema.generated", "target/classes"),
            "vanillabp/schema/flyway/postgresql/V%s__vanillabp_schema.sql".formatted(version));
    assertTrue(Files.exists(path), "generated file is missing: "
        + path.toAbsolutePath());
    return Files.readString(path);

  }

  private static Set<String> tablesOf(
      final Connection connection) throws Exception {

    final var tables = new LinkedHashSet<String>();
    try (var resultSet = connection
        .getMetaData()
        .getTables(null, "public", "%", new String[]{
            "TABLE"
        })) {
      while (resultSet.next()) {
        tables.add(resultSet.getString("TABLE_NAME").toUpperCase());
      }
    }
    return tables;

  }

  @Test
  @DisplayName("PostgreSQL accepts the generated SQL and ends up with every table of the changelog")
  public void postgresAcceptsTheGeneratedSql() throws Exception {

    try (var connection = DriverManager
        .getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())) {

      // Run it the way Flyway runs a migration: the statements of the file, in order. Comment
      // lines are dropped first. Their prose has apostrophes, and a naive split would take them
      // for string literals. Flyway's own parser knows the difference.
      for (final var version : VERSIONS) {
        final var withoutComments = generatedSql(version)
            .lines()
            .filter(line -> !line.stripLeading().startsWith("--"))
            .collect(java.util.stream.Collectors.joining("\n"));
        for (final var statement : withoutComments.split(";")) {
          final var sql = statement.strip();
          if (sql.isEmpty()) {
            continue;
          }
          try (var jdbcStatement = connection.createStatement()) {
            jdbcStatement.execute(sql);
          }
        }
      }

      // The tables which have to be there come from the changelog the SQL was generated from.
      // A list here would have stayed at two tables when the third one arrived.
      final var tables = tablesOf(connection);
      assertTrue(
          tables.containsAll(ChangelogDescription.of(Map.of()).tableNames()),
          """
              The generated SQL has to create every table the changelog describes. Missing here \
              but present in the changelog means the liquibase-maven-plugin execution of that \
              version has no label for the new changeset (see schema/README.md). What PostgreSQL \
              ended up with: %s"""
              .formatted(tables));

      // The constraint the outbox relies on is really there.
      try (var jdbcStatement = connection.createStatement()) {
        jdbcStatement
            .executeUpdate(
                """
                    INSERT INTO VANILLABP_PHASE_TWO_OUTBOX \
                    (ID, WORKFLOW_MODULE_ID, BPMN_PROCESS_ID, OPERATION, IDEMPOTENCY_KEY, DEDUP_KEY, \
                    STATUS, CREATED_AT, ATTEMPTS, NEXT_ATTEMPT_AT) VALUES \
                    ('1', 'module', 'Process', 'START', 'key-1', 'key-1', 'OPEN', now(), 0, now())""");
      }
      final var duplicate = org.junit.jupiter.api.Assertions
          .assertThrows(
              java.sql.SQLException.class,
              () -> {
                try (var jdbcStatement = connection.createStatement()) {
                  jdbcStatement
                      .executeUpdate(
                          """
                              INSERT INTO VANILLABP_PHASE_TWO_OUTBOX \
                              (ID, WORKFLOW_MODULE_ID, BPMN_PROCESS_ID, OPERATION, IDEMPOTENCY_KEY, \
                              DEDUP_KEY, STATUS, CREATED_AT, ATTEMPTS, NEXT_ATTEMPT_AT) VALUES \
                              ('2', 'module', 'Process', 'START', 'key-1', 'key-1', 'OPEN', now(), 0, now())""");
                }
              });
      assertEquals("23505", duplicate.getSQLState(), duplicate.getMessage());

    }

  }

}
