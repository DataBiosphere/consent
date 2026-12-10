package org.broadinstitute.consent.http.service.dao;

import com.google.inject.Inject;
import java.util.List;
import org.jdbi.v3.core.Jdbi;

public class SearchRowServiceDAO {

  private final Jdbi jdbi;

  @Inject
  public SearchRowServiceDAO(Jdbi jdbi) {
    this.jdbi = jdbi;
  }

  /**
   * Builds again the row of one dataset in its own transaction, with the locks of a live write, so
   * a removal that commits first is kept.
   *
   * @return false when the dataset is no longer published, or is gone
   */
  public boolean rebuild(Integer datasetId) {
    return jdbi.inTransaction(
        handle -> {
          DatasetPublication.lockForWrite(handle, List.of(datasetId));
          return !DatasetPublication.refresh(handle, List.of(datasetId)).isEmpty();
        });
  }
}
