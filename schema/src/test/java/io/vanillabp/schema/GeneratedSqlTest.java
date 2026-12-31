package io.vanillabp.schema;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * What the generated SQL says for the databases this repository does not run. It reads the files as
 * they are in the artifact.
 */
@ExtendWith(SuppressOutputExtension.class)
public class GeneratedSqlTest {

  private static final Path FLYWAY = Path.of("target/classes/vanillabp/schema/flyway");

  @ParameterizedTest(name = "{0}")
  @DisplayName("The key of a repeated call is compared byte by byte")
  @CsvSource(
      delimiter = ';',
      value = {
          "mysql; CALL_KEY VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL", "mariadb; CALL_KEY VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL", "mssql; CALL_KEY varchar(512) COLLATE Latin1_General_100_BIN2 NOT NULL"
      })
  public void theKeyOfARepeatedCall(
      final String database,
      final String column) throws Exception {

    final var sql = Files.readString(FLYWAY.resolve(database).resolve("V2.1.0__vanillabp_schema.sql"));

    assertTrue(sql.contains(column), sql);

  }

}
