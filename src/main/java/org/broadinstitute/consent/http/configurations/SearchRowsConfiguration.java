package org.broadinstitute.consent.http.configurations;

/**
 * Optional {@code searchRows} block: whether dataset changes also write their PostgreSQL search
 * rows. Off until the publication check of the environment agrees.
 *
 * <p>Covers the dataset update, patch, data use and approval writes, and the registration, study
 * update, study patch, custodian and asset resync writes, of {@code DatasetServiceDAO}. An index
 * removal through {@code updateDatasetIndex(..., false)} leaves the row in place, and a dataset's
 * conversion to a study leaves the rows of its study's datasets stale.
 *
 * <p>It also covers a user's redaction, in {@code UserServiceDAO}.
 */
public class SearchRowsConfiguration {

  private boolean writes = false;

  public boolean isWrites() {
    return writes;
  }

  public void setWrites(boolean writes) {
    this.writes = writes;
  }
}
