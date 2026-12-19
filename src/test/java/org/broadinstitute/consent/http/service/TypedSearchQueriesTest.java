package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.sql.SQLException;
import java.time.Duration;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.service.TypedSearchQueries.QueryBudget;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.Test;

class TypedSearchQueriesTest extends DAOTestHelper {

  @Test
  void aSpentBudgetStopsTheNextQuery() {
    TypedSearchQueries queries = new TypedSearchQueries(jdbi, Duration.ZERO);

    assertThrows(
        QueryBudget.Exhausted.class,
        () ->
            queries.run(
                budget -> {
                  budget.next();
                  return null;
                }));
  }

  @Test
  void aQueryPastTheBudgetIsCancelled() {
    TypedSearchQueries queries = new TypedSearchQueries(jdbi, Duration.ofMillis(200));

    UnableToExecuteStatementException e =
        assertThrows(
            UnableToExecuteStatementException.class,
            () ->
                queries.run(
                    budget -> {
                      budget.next();
                      return jdbi.withHandle(h -> h.execute("SELECT pg_sleep(2)"));
                    }));

    assertEquals("57014", ((SQLException) e.getCause()).getSQLState());
  }

  @Test
  void aQueryPastItsOwnLimitIsCancelledWithinTheBudget() {
    TypedSearchQueries queries = new TypedSearchQueries(jdbi, Duration.ofSeconds(30));

    UnableToExecuteStatementException e =
        assertThrows(
            UnableToExecuteStatementException.class,
            () ->
                queries.run(
                    budget -> {
                      budget.next(Duration.ofMillis(200));
                      return jdbi.withHandle(h -> h.execute("SELECT pg_sleep(2)"));
                    }));

    assertEquals("57014", ((SQLException) e.getCause()).getSQLState());
  }

  @Test
  void theDaosOfTheServicesReadOnly() {
    Integer userId = createUser().getUserId();
    TypedSearchQueries queries = new TypedSearchQueries(jdbi, Duration.ofSeconds(30));
    DatasetDAO dao = jdbi.onDemand(DatasetDAO.class);

    UnableToExecuteStatementException e =
        assertThrows(
            UnableToExecuteStatementException.class,
            () -> queries.run(budget -> dao.insertDataset("name", userId, null, null, null)));

    assertEquals("25006", ((SQLException) e.getCause()).getSQLState());
  }
}
