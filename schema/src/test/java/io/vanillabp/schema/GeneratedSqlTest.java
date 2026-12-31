package io.vanillabp.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

  /**
   * Flyway keeps the checksum of a file it applied, comments included, and refuses to go on once the
   * file differs. So the file of a released version has to come out of every later build with the
   * same bytes.
   * <p>
   * The checksums are the ones of <code>io.vanillabp:vanillabp-schema:2.0.1</code> on Maven Central. The
   * files of 2.0.0 are the same, except for MySQL and MariaDB. There, each of the two builds wrote its
   * own time into the header. The younger one is kept.
   */
  @ParameterizedTest(name = "{0}")
  @DisplayName("The file of a released version is the published one, byte for byte")
  @CsvSource(
      delimiter = ';',
      value = {
          "h2; aaaf53c49eb7e649b9987fda2404f46252cf15fb802d7845e01e0e44ca9eca23", "postgresql; 67647ccf5e420505b8daff42cb18d2f5ef5732c5310f32be415fe7c96b727362", "mysql; eef6419709dcc5db518514900b41efbc93f5943becb432b7e0a814d00ac4755f", "mariadb; 7d162a2730419d3ff2867182b3cf21f25143c6553333208df5b52051fbdb8060", "mssql; 627f5a378c1208ad1375e4d31faaf1f34e8bd7b741fbc7b46386f2aa1a11f57c", "oracle; f987c1e73c2eb606be1b71dbcb98ae12f818bb539619f901e22e5681d909ab67", "db2; 6a5144289f18925b859c163a8fa75ab69469b6908cb86133ab7f2a375212eebb"
      })
  public void theFileOfAReleasedVersion(
      final String database,
      final String checksum) throws Exception {

    final var file = Files.readAllBytes(FLYWAY.resolve(database).resolve("V2.0.0__vanillabp_schema.sql"));

    assertEquals(
        checksum,
        HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(file)),
        """
            The build changed the file of a released version for %s! An application which applied it \
            with Flyway cannot start any more. If a new version of Liquibase wrote it differently, \
            correct that in schema/pom.xml, next to the other replacements."""
            .formatted(database));

  }

  @Test
  @DisplayName("No file which is not released yet says where, when or with which Liquibase it was built")
  public void nothingOfTheBuildMachine() throws Exception {

    final List<Path> files;
    try (var all = Files.walk(FLYWAY)) {
      files = all
          .filter(Files::isRegularFile)
          .filter(file -> !file.getFileName().toString().startsWith("V2.0.0__"))
          .toList();
    }
    assertFalse(files.isEmpty(), "no generated file found");
    for (final var file : files) {
      final var sql = Files.readString(file);
      assertFalse(sql.contains(Path.of("").toAbsolutePath().toString()), () -> file
          + " holds the path of this build");
      assertFalse(
          Pattern.compile("(changeLogFile=|Ran at:|Liquibase version:|/home/|[A-Z]:\\\\)").matcher(sql).find(),
          () -> file
              + " holds something which differs from build to build:\n"
              + sql);
    }

  }

}
