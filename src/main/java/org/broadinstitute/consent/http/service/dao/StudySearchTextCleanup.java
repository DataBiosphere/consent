package org.broadinstitute.consent.http.service.dao;

import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.JdbiException;

/** Deletes the indexed text of each study that has no search row left. */
public class StudySearchTextCleanup implements ConsentLogger {

  /**
   * Call it after the commit of a change that can delete or move the last search row of a study. It
   * has its own transaction, so that change takes no lock for it. Unused text matches no dataset: a
   * failure is only logged, and the next call deletes what is left. It runs also while the search
   * row writes are off: a delete then still drops the search rows, and text from before can stay.
   */
  public void run(Jdbi jdbi) {
    try {
      jdbi.useTransaction(
          handle -> {
            DatasetSearchDocumentDAO dao = handle.attach(DatasetSearchDocumentDAO.class);
            dao.deleteStudySearchWithoutRows(dao.lockStudySearchWithoutRows());
          });
    } catch (JdbiException e) {
      logException(e);
    }
  }
}
