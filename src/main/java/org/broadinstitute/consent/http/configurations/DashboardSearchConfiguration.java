package org.broadinstitute.consent.http.configurations;

import jakarta.validation.constraints.NotNull;

/** Optional {@code dashboardSearch} block: which store computes the dashboard search counts. */
public class DashboardSearchConfiguration {

  public enum Provider {
    ELASTICSEARCH,
    /** The Researcher, DAC and Signing Official dashboard counts in PostgreSQL. */
    POSTGRESQL
  }

  @NotNull private Provider provider = Provider.ELASTICSEARCH;

  public Provider getProvider() {
    return provider;
  }

  public void setProvider(Provider provider) {
    this.provider = provider;
  }
}
