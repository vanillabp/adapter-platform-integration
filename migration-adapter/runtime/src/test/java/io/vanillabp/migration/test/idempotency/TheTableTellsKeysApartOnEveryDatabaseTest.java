package io.vanillabp.migration.test.idempotency;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.SQLException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mockito;

import io.vanillabp.integration.adapter.migration.idempotency.JdbcIdempotentCallStore;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * MySQL, MariaDB and SQL Server compare a text without looking at upper and lower case, unless the
 * column says otherwise. Two keys which differ in one letter would then count as one call, and the
 * work of the second one would be skipped.
 * <p>
 * This reads the statement the store runs. It was not run on these databases, because this
 * repository tests against H2 and PostgreSQL only.
 */
@ExtendWith(SuppressOutputExtension.class)
public class TheTableTellsKeysApartOnEveryDatabaseTest {

  @ParameterizedTest(name = "{0}")
  @DisplayName("The column of the key compares byte by byte")
  @CsvSource(
      delimiter = ';',
      value = {
          "MySQL; CALL_KEY VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL PRIMARY KEY", "MariaDB; CALL_KEY VARCHAR(512) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL PRIMARY KEY", "Microsoft SQL Server; CALL_KEY VARCHAR(512) COLLATE Latin1_General_100_BIN2 NOT NULL PRIMARY KEY", "Oracle; CALL_KEY VARCHAR(512) NOT NULL PRIMARY KEY", "DB2/LINUXX8664; CALL_KEY VARCHAR(512) NOT NULL PRIMARY KEY", "PostgreSQL; CALL_KEY VARCHAR(512) NOT NULL PRIMARY KEY", "H2; CALL_KEY VARCHAR(512) NOT NULL PRIMARY KEY"
      })
  public void theColumnOfTheKey(
      final String product,
      final String column) throws SQLException {

    final var connection = Mockito.mock(Connection.class, Mockito.RETURNS_DEEP_STUBS);
    Mockito.when(connection.getMetaData().getDatabaseProductName()).thenReturn(product);
    Mockito.when(connection.createStatement().executeUpdate(Mockito.anyString())).thenThrow(new SQLException());

    // the message about a refused DDL shows the statement
    final var message = assertThrows(
        IllegalStateException.class,
        () -> new JdbcIdempotentCallStore(TestConnections.to(() -> connection), "CALLS").prepare(true))
        .getMessage();

    assertTrue(message.contains(column), message);

  }

}
