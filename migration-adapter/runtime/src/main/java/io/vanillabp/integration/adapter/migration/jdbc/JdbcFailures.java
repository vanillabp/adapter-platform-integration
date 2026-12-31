package io.vanillabp.integration.adapter.migration.jdbc;

import java.sql.SQLException;
import java.sql.SQLIntegrityConstraintViolationException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransientConnectionException;
import java.util.Set;

import io.vanillabp.integration.adapter.migration.transaction.TransactionLoss;

/**
 * What a failure of the database means. Every JDBC store of VanillaBP asks here.
 */
public final class JdbcFailures {

  /**
   * The SQL states which mean it on every database: a failed serialization or a deadlock
   * (<code>40001</code>), and what PostgreSQL says about a deadlock (<code>40P01</code>) and about
   * a lock which was not given up within <code>lock_timeout</code> (<code>55P03</code>).
   */
  private static final Set<String> HELD_UP_STATES = Set.of("40001", "40P01", "55P03");

  /**
   * The codes of the databases whose SQL state says nothing or too much. H2 answers a lock timeout
   * with the state of any timeout, for example. The numbers of the databases do not get in each
   * other's way: none of them is an error of another database which a plain insert, select or delete
   * can meet.
   */
  private static final Set<Integer> HELD_UP_CODES = Set
      .of(
          // H2: a concurrent update of the same row, a lock timeout
          90131, 50200,
          // MySQL and MariaDB: a lock timeout, a deadlock. 1205 is also the deadlock of SQL Server
          1205, 1213,
          // SQL Server: a lock timeout
          1222,
          // Oracle: resource busy, a deadlock, a distributed lock timeout, a failed serialization,
          // a timeout of a wait for a lock
          54, 60, 2049, 8177, 30006,
          // DB2: a deadlock or a lock timeout, with a rollback and without one
          -911, -913);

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

  /**
   * Whether the given exception says that another transaction holds what the statement needs: a
   * lock which was not given up in time, a deadlock, or a failed serialization. The same statement
   * may work later.
   * <p>
   * A connection which could not be had is not one of them, and neither is a statement which took
   * too long for another reason. {@link TransactionLoss} answers another question: whether the
   * transaction is over.
   *
   * @param e The exception raised by the statement
   * @return Whether the statement was held up by another transaction
   */
  public static boolean isHeldUpByAnotherTransaction(
      final SQLException e) {

    if ((e instanceof SQLTransientConnectionException) || (e instanceof SQLNonTransientConnectionException)) {
      // a pool passes on whatever state it saw last
      return false;
    }
    return HELD_UP_CODES.contains(e.getErrorCode()) || ((e.getSQLState() != null) && HELD_UP_STATES
        .contains(e.getSQLState()));

  }

}
