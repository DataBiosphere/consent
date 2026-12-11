package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.models.SearchRowCheck;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.transaction.TransactionIsolationLevel;

/** Admin operations on the whole search table (design section 9.4, second gate). */
public class SearchRowService {

  private final Jdbi jdbi;

  @Inject
  public SearchRowService(Jdbi jdbi) {
    this.jdbi = jdbi;
  }

  /** Read-only. Both lists come from one snapshot, so they agree with each other. */
  public SearchRowCheck check() {
    return jdbi.inTransaction(
        TransactionIsolationLevel.REPEATABLE_READ,
        handle -> {
          DatasetSearchDocumentDAO dao = handle.attach(DatasetSearchDocumentDAO.class);
          return new SearchRowCheck(
              dao.findPublishedWithoutRow(), dao.findRowsWithoutPublication());
        });
  }
}
