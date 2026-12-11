package org.broadinstitute.consent.http.configurations;

/**
 * Optional {@code searchRows} block: whether dataset changes also write their PostgreSQL search
 * rows. Off until the publication check of the environment agrees.
 *
 * <p>Covers the dataset update, patch, data use and approval writes, and the registration and study
 * update writes, of {@code DatasetServiceDAO}. An index removal through {@code
 * updateDatasetIndex(..., false)} leaves the row in place, and a study patch or custodian change
 * leaves the rows of its datasets stale.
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
