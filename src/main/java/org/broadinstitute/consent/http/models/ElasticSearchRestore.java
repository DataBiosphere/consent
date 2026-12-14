package org.broadinstitute.consent.http.models;

import java.util.List;

/** The results of a rebuild of the Elasticsearch index from the published set (rollback). */
public final class ElasticSearchRestore {

  private ElasticSearchRestore() {}

  /**
   * One page of the send.
   *
   * @param sent how many published datasets Elasticsearch indexed
   * @param skipped datasets listed as published that were removed or deleted before the send
   * @param failed datasets that Elasticsearch did not index
   * @param nextAfterDatasetId the {@code afterDatasetId} of the next page, or null on the last page
   */
  public record Page(
      int sent, List<Integer> skipped, List<Integer> failed, Integer nextAfterDatasetId) {}
}
