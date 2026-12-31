package io.vanillabp.integration.adapter.migration.jdbc;

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;

/**
 * What a failure of the database means. Every JDBC store of VanillaBP asks here.
 */
public final class JdbcFailures {

  private JdbcFailures() {
  }

  /**
   * Whether the given exception signals a violated unique constraint. For a store that means
   * that the row it wanted to write is there already.
   *
   * @param e The exception raised by the insert
   * @return Whether the insert failed due to a duplicate key
   */
  public static boolean isDuplicateKey(
      final SQLException e) {

    // the JDBC driver of PostgreSQL does not map unique violations to the special subclass.
    // For such drivers, fall back to the standard SQL state class 23 (integrity constraint
    // violation)
    return (e instanceof SQLIntegrityConstraintViolationException) || ((e.getSQLState() != null) && e
        .getSQLState()
        .startsWith("23"));

  }

}
