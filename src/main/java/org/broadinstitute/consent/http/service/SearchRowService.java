package org.broadinstitute.consent.http.service;

import jakarta.ws.rs.WebApplicationException;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.SearchRowCheck;
import org.broadinstitute.consent.http.models.SearchRowRebuild;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.dao.SearchRowServiceDAO;
import org.broadinstitute.consent.http.service.dao.StudySearchTextCleanup;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;

/** Admin operations on the whole search table (design section 9.4, second gate). */
public class SearchRowService implements ConsentLogger {

  private static final String DEADLOCK = "40P01";

  private final Jdbi jdbi;
  private final DatasetSearchDocumentDAO searchDocumentDAO;
  private final SearchRowServiceDAO serviceDAO;
  private final boolean searchRowWrites;

  public SearchRowService(Jdbi jdbi, SearchRowServiceDAO serviceDAO, boolean searchRowWrites) {
    this.jdbi = jdbi;
    this.searchDocumentDAO = jdbi.onDemand(DatasetSearchDocumentDAO.class);
    this.serviceDAO = serviceDAO;
    this.searchRowWrites = searchRowWrites;
  }

  /** Read-only. The lists come from one snapshot, so they agree with each other. */
  public SearchRowCheck check() {
    return jdbi.inTransaction(
        TransactionIsolationLevel.REPEATABLE_READ,
        handle -> {
          DatasetSearchDocumentDAO dao = handle.attach(DatasetSearchDocumentDAO.class);
          return new SearchRowCheck(
              dao.findPublishedWithoutRowOrText(),
              dao.findRowsWithoutPublication(),
              dao.findStudySearchWithoutRows());
        });
  }

  /**
   * Builds again the rows of up to {@code limit} published datasets after {@code afterDatasetId},
   * one transaction each, for the first fill and after a change to the document shape. It publishes
   * nothing. A failed dataset is reported and the page goes on. Each page then deletes the text of
   * each study that has no search row left, which a failed cleanup can leave.
   *
   * @throws ConsentConflictException while the search row writes are off: a row built then would
   *     not follow later changes
   */
  public SearchRowRebuild rebuild(User admin, int afterDatasetId, int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be 1 or more");
    }
    if (!searchRowWrites) {
      throw new ConsentConflictException(
          "Search row writes are off; turn them on before the rows are rebuilt");
    }
    List<Integer> found = searchDocumentDAO.findPublishedDatasetIds(afterDatasetId, limit + 1);
    List<Integer> datasetIds = found.subList(0, Math.min(limit, found.size()));
    logInfo(
        "User %d rebuilds the search rows of %d datasets after dataset %d"
            .formatted(admin.getUserId(), datasetIds.size(), afterDatasetId));
    int rebuilt = 0;
    List<Integer> skipped = new ArrayList<>();
    List<SearchRowRebuild.Failure> failed = new ArrayList<>();
    for (Integer datasetId : datasetIds) {
      try {
        if (serviceDAO.rebuild(datasetId)) {
          rebuilt++;
        } else {
          skipped.add(datasetId);
        }
      } catch (RuntimeException e) {
        // The exception can hold the bound document, and with it user emails, so only its kind.
        logWarn(
            "Search row rebuild of dataset %d failed: %s, SQL states %s"
                .formatted(datasetId, e.getClass().getSimpleName(), sqlStates(e)));
        failed.add(failure(datasetId, e));
      }
    }
    SearchRowRebuild result =
        new SearchRowRebuild(
            rebuilt, skipped, failed, found.size() > limit ? datasetIds.getLast() : null);
    new StudySearchTextCleanup().run(jdbi);
    logInfo("Search row rebuild finished: %s".formatted(result));
    return result;
  }

  private static SearchRowRebuild.Failure failure(Integer datasetId, RuntimeException e) {
    if (e instanceof WebApplicationException w) {
      return new SearchRowRebuild.Failure(datasetId, w.getResponse().getStatus(), w.getMessage());
    }
    return sqlStates(e).contains(DEADLOCK)
        ? new SearchRowRebuild.Failure(
            datasetId, 409, "Another change held the same data; run the page again")
        : new SearchRowRebuild.Failure(datasetId, 500, "Unexpected error; see the server log");
  }

  private static List<String> sqlStates(Throwable e) {
    return ExceptionUtils.getThrowableList(e).stream()
        .filter(SQLException.class::isInstance)
        .map(t -> ((SQLException) t).getSQLState())
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }
}
