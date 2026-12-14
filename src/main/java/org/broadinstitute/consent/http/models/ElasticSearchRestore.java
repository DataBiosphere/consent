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

  /**
   * The deletion of the documents outside the published set, and the comparison after it.
   *
   * @param complete false when a scan of the index did not read every document
   * @param problem why a scan stopped early, or null
   * @param deleted the document ids it deleted
   * @param notDeleted the document ids whose delete Elasticsearch did not confirm
   * @param missing published datasets with no document after the deletion
   * @param extra document ids outside the published set after the deletion
   * @param idsMatch whether the ids in the index equal the published set
   */
  public record Prune(
      boolean complete,
      String problem,
      List<String> deleted,
      List<String> notDeleted,
      List<Integer> missing,
      List<String> extra,
      boolean idsMatch) {}
}
