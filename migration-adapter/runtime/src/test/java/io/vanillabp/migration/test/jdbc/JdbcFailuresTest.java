package io.vanillabp.migration.test.jdbc;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.SQLTransientConnectionException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import io.vanillabp.integration.adapter.migration.jdbc.JdbcFailures;
import io.vanillabp.integration.test.utils.SuppressOutputExtension;

/**
 * Which failures say that another transaction holds a row. The codes of H2 and PostgreSQL are also
 * tested on these databases, where the store of the repeated calls is tested. Nothing here runs on
 * the others. Their codes were compared with the documentation of the vendors, except ORA-08177.
 */
@ExtendWith(SuppressOutputExtension.class)
public class JdbcFailuresTest {

  @ParameterizedTest(name = "{0}")
  @DisplayName("A lock which was not given up in time, a deadlock and a failed serialization")
  @CsvSource({
      "H2 concurrent update, 90131, 90131", "H2 lock timeout, HYT00, 50200", "H2 deadlock, 40001, 40001", "PostgreSQL lock timeout, 55P03, 0", "PostgreSQL deadlock, 40P01, 0", "PostgreSQL serialization, 40001, 0", "MySQL lock timeout, 40001, 1205", "MariaDB lock timeout, HY000, 1205", "MySQL and MariaDB deadlock, 40001, 1213", "SQL Server lock timeout, S0051, 1222", "SQL Server deadlock, 40001, 1205", "Oracle deadlock, 61000, 60", "Oracle resource busy, 61000, 54", "Oracle lock timeout, 72000, 30006", "Oracle lock timeout of a distributed transaction, 42000, 2049", "Oracle serialization, 72000, 8177", "DB2 deadlock or lock timeout with a rollback, 40001, -911", "DB2 deadlock or lock timeout, 57033, -913"
  })
  public void anotherTransactionHoldsTheRow(
      final String what,
      final String state,
      final int code) {

    assertTrue(JdbcFailures.isHeldUpByAnotherTransaction(new SQLException(what, state, code)));

  }

  @ParameterizedTest(name = "{0}")
  @DisplayName("A failure which says nothing about another transaction")
  @CsvSource({
      "H2 statement timeout, 57014, 57014", "PostgreSQL statement timeout, 57014, 0", "PostgreSQL after an earlier failure, 25P02, 0", "PostgreSQL unknown table, 42P01, 0", "MySQL statement timeout, HY000, 3024", "SQL Server unknown table, S0002, 208", "Oracle unknown table, 42000, 942", "DB2 statement timeout, 57014, -952", "Duplicate key, 23505, 23505", "nothing at all, , 0"
  })
  public void anythingElse(
      final String what,
      final String state,
      final int code) {

    assertFalse(JdbcFailures.isHeldUpByAnotherTransaction(new SQLException(what, state, code)));

  }

  @Test
  @DisplayName("A connection which could not be had is no lock, whatever code the pool passes on")
  public void aConnectionWhichCouldNotBeHad() {

    assertFalse(
        JdbcFailures.isHeldUpByAnotherTransaction(new SQLTransientConnectionException("the pool is empty", "40001")));
    assertFalse(JdbcFailures.isHeldUpByAnotherTransaction(new SQLTimeoutException("a query took too long")));

  }

}
