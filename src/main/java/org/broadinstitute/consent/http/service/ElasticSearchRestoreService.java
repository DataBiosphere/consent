package org.broadinstitute.consent.http.service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.ElasticSearchRestore;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.jdbi.v3.core.Jdbi;

/**
 * Rebuilds the Elasticsearch index from the published set, for the rollback after Elasticsearch
 * access was disabled (design section 9.2). Unlike {@code POST /api/dataset/index}, it sends no
 * dataset an admin removed.
 */
public class ElasticSearchRestoreService implements ConsentLogger {

  private final DatasetSearchDocumentDAO searchDocumentDAO;
  private final ElasticSearchService elasticSearchService;
  private final boolean indexingDisabled;
  private final boolean searchRowWrites;

  public ElasticSearchRestoreService(
      Jdbi jdbi,
      ElasticSearchService elasticSearchService,
      boolean indexingDisabled,
      boolean searchRowWrites) {
    this.searchDocumentDAO = jdbi.onDemand(DatasetSearchDocumentDAO.class);
    this.elasticSearchService = elasticSearchService;
    this.indexingDisabled = indexingDisabled;
    this.searchRowWrites = searchRowWrites;
  }

  /**
   * Sends up to {@code limit} published datasets after {@code afterDatasetId} in one bulk request.
   * Each dataset's publication is read again before the send; the read takes no lock, so a removal
   * or an edit that commits during the send can leave an older document.
   */
  public ElasticSearchRestore.Page send(User admin, int afterDatasetId, int limit) {
    if (limit < 1) {
      throw new IllegalArgumentException("limit must be 1 or more");
    }
    requireWritable();
    List<Integer> found = searchDocumentDAO.findPublishedDatasetIds(afterDatasetId, limit + 1);
    List<Integer> datasetIds = found.subList(0, Math.min(limit, found.size()));
    logInfo(
        "User %d sends %d published datasets after dataset %d to Elasticsearch"
            .formatted(admin.getUserId(), datasetIds.size(), afterDatasetId));
    ElasticSearchService.Reindex reindex = reindex(datasetIds);
    ElasticSearchRestore.Page page =
        new ElasticSearchRestore.Page(
            reindex.sent().size() - reindex.failed().size(),
            datasetIds.stream().filter(id -> !reindex.sent().contains(id)).toList(),
            sorted(reindex.failed()),
            found.size() > limit ? datasetIds.getLast() : null);
    logInfo("Elasticsearch send finished: %s".formatted(page));
    return page;
  }

  /**
   * A page that failed whole is sent again one dataset at a time, so that one document that cannot
   * be built fails only its own dataset.
   */
  private ElasticSearchService.Reindex reindex(List<Integer> datasetIds) {
    ElasticSearchService.Reindex reindex = elasticSearchService.reindexIndexedDatasets(datasetIds);
    if (reindex.requestFailed()
        || reindex.sent().size() < 2
        || !reindex.failed().equals(reindex.sent())) {
      return reindex;
    }
    Set<Integer> sent = new HashSet<>();
    Set<Integer> failed = new HashSet<>();
    for (Integer datasetId : sorted(reindex.sent())) {
      ElasticSearchService.Reindex single =
          elasticSearchService.reindexIndexedDatasets(List.of(datasetId));
      sent.addAll(single.sent());
      failed.addAll(single.failed());
    }
    return new ElasticSearchService.Reindex(sent, failed);
  }

  private void requireWritable() {
    if (indexingDisabled) {
      throw new ConsentConflictException("Elasticsearch indexing is disabled; turn it on first");
    }
    if (!searchRowWrites) {
      throw new ConsentConflictException(
          "Search row writes are off; with them off a send records datasets as published");
    }
  }

  private static List<Integer> sorted(Set<Integer> ids) {
    return ids.stream().sorted().toList();
  }
}
