package org.broadinstitute.consent.http.configurations;

/**
 * Optional {@code searchRows} block: whether dataset changes also write their PostgreSQL search
 * rows. Off until the publication check of the environment agrees.
 *
 * <p>Covers only the dataset update, patch and data use writes of {@code DatasetServiceDAO}, and
 * the rule fields that a DAC rule toggle changes in {@code DACAutomationRuleServiceDAO}. An index
 * removal through {@code updateDatasetIndex(..., false)} leaves the row in place, and a study
 * update leaves the rows of its datasets stale.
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
