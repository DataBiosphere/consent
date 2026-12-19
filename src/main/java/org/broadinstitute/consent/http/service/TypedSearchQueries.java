package org.broadinstitute.consent.http.service;

import java.time.Duration;
import java.util.function.Function;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;

/**
 * Runs the queries of one typed search request in one read-only snapshot, under one time budget
 * (typed search contract, section 8). The DAOs of the services share the transaction's handle.
 */
public class TypedSearchQueries {

  private final Jdbi jdbi;
  private final Duration budget;

  public TypedSearchQueries(Jdbi jdbi, Duration budget) {
    this.jdbi = jdbi;
    this.budget = budget;
  }

  /**
   * @param work The queries of the request; it calls {@link QueryBudget#next} before each one
   */
  public <T> T run(Function<QueryBudget, T> work) {
    return jdbi.inTransaction(
        TransactionIsolationLevel.REPEATABLE_READ,
        handle -> {
          handle.execute("SET TRANSACTION READ ONLY");
          return work.apply(new QueryBudget(handle, budget));
        });
  }

  /**
   * The time left for the queries of one request. Each query runs with a statement timeout of the
   * time left, so a query past the budget fails with SQLSTATE 57014.
   */
  public static class QueryBudget {

    /** The budget ran out between two queries. */
    public static final class Exhausted extends RuntimeException {
      Exhausted() {
        super("The query budget ran out");
      }
    }

    private final Handle handle;
    private final long deadline;

    QueryBudget(Handle handle, Duration budget) {
      this.handle = handle;
      this.deadline = System.nanoTime() + budget.toNanos();
    }

    /**
     * @throws Exhausted when no time is left
     */
    public void next() {
      next(null);
    }

    /**
     * @param limit The most time the next query may take, or null for all the time left
     * @throws Exhausted when no time is left
     */
    public void next(Duration limit) {
      long left = Duration.ofNanos(deadline - System.nanoTime()).toMillis();
      if (left < 1) {
        throw new Exhausted();
      }
      long timeout = limit == null ? left : Math.min(left, Math.max(1, limit.toMillis()));
      handle
          .createQuery("SELECT set_config('statement_timeout', :timeout, true)")
          .bind("timeout", Long.toString(timeout))
          .mapTo(String.class)
          .one();
    }
  }
}
