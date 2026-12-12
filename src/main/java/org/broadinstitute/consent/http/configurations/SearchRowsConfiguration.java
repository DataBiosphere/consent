package org.broadinstitute.consent.http.configurations;

/**
 * Optional {@code searchRows} block: whether dataset changes also write their PostgreSQL search
 * rows. Off until the publication check of the environment agrees.
 *
 * <p>Covers the dataset update, patch, data use and approval writes, the registration, study
 * update, study patch, custodian, asset resync and study conversion writes, of {@code
 * DatasetServiceDAO}, and the admin publish and removal. With it on, Elasticsearch sends leave
 * {@code indexed_date} alone and skip unpublished datasets.
 *
 * <p>It also covers a user's redaction, in {@code UserServiceDAO}, and the conversion of DAC
 * datasets to external, in {@code DacServiceDAO}.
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
