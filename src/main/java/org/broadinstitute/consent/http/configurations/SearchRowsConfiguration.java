package org.broadinstitute.consent.http.configurations;

/**
 * Optional {@code searchRows} block: whether dataset changes also write their PostgreSQL search
 * rows. Off until the publication check of the environment agrees.
 *
 * <p>Covers the dataset update, patch, data use and approval writes, the registration, study
 * update, study patch, custodian and asset resync writes, of {@code DatasetServiceDAO}, and the
 * admin publish and removal. A dataset's conversion to a study leaves the rows of its study's
 * datasets stale. With it on, Elasticsearch sends leave {@code indexed_date} alone and skip
 * unpublished datasets.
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
