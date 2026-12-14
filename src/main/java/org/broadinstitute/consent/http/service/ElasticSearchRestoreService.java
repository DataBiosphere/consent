package org.broadinstitute.consent.http.service;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.ElasticSearchRestore;
import org.broadinstitute.consent.http.models.PublicationCheck;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.jdbi.v3.core.Jdbi;

/**
 * Rebuilds the Elasticsearch index from the published set, for the rollback after Elasticsearch
 * access was disabled (design section 9.2). Unlike {@code POST /api/dataset/index}, it sends no
 * dataset an admin removed, and it deletes the documents outside the published set.
 */
public class ElasticSearchRestoreService implements ConsentLogger {

  private final DatasetDAO datasetDAO;
  private final DatasetSearchDocumentDAO searchDocumentDAO;
  private final ElasticSearchService elasticSearchService;
  private final boolean indexingDisabled;
  private final boolean searchRowWrites;

  public ElasticSearchRestoreService(
      Jdbi jdbi,
      ElasticSearchService elasticSearchService,
      boolean indexingDisabled,
      boolean searchRowWrites) {
    this.datasetDAO = jdbi.onDemand(DatasetDAO.class);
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

  /**
   * Deletes each document outside the published set, then scans the index again and compares its
   * ids with the published set.
   *
   * @throws ConsentConflictException when nothing is published but the index holds documents
   */
  public ElasticSearchRestore.Prune prune(User admin) {
    requireWritable();
    PublicationCheck.DocumentScan scan = refreshAndScan();
    if (scan.problem() != null) {
      return incomplete(scan.problem(), List.of(), List.of());
    }
    Set<Integer> publishedBefore = publishedIds();
    if (publishedBefore.isEmpty() && !scan.ids().isEmpty()) {
      throw new ConsentConflictException(
          "No dataset is published, so every document would be deleted; nothing was deleted");
    }
    List<String> deleted = new ArrayList<>();
    List<String> notDeleted = new ArrayList<>();
    for (String documentId : extra(scan.ids(), publishedBefore)) {
      try {
        (elasticSearchService.deleteExtraDocument(documentId) ? deleted : notDeleted)
            .add(documentId);
      } catch (IOException | RuntimeException e) {
        logWarn("Unable to delete Elasticsearch document %s".formatted(documentId), e);
        notDeleted.add(documentId);
      }
    }
    logInfo(
        "User %d deleted %d Elasticsearch documents outside the published set; %d failed"
            .formatted(admin.getUserId(), deleted.size(), notDeleted.size()));
    PublicationCheck.DocumentScan after = refreshAndScan();
    if (after.problem() != null) {
      return incomplete(after.problem(), deleted, notDeleted);
    }
    Set<Integer> published;
    try {
      published = publishedIds();
    } catch (RuntimeException e) {
      logWarn("Unable to read the published set after the deletes", e);
      return incomplete("The published set could not be read", deleted, notDeleted);
    }
    Set<Integer> documents = new HashSet<>();
    after.ids().forEach(id -> documents.add(PublicationCheck.datasetId(id)));
    List<Integer> missing = published.stream().filter(id -> !documents.contains(id)).toList();
    List<String> extra = extra(after.ids(), published);
    return new ElasticSearchRestore.Prune(
        true, null, deleted, notDeleted, missing, extra, missing.isEmpty() && extra.isEmpty());
  }

  /** A document sent within the refresh interval is not yet visible to a scan. */
  private PublicationCheck.DocumentScan refreshAndScan() {
    try {
      elasticSearchService.refreshIndex();
    } catch (IOException | RuntimeException e) {
      logWarn("Unable to refresh the dataset index", e);
      return new PublicationCheck.DocumentScan(List.of(), "The Elasticsearch refresh failed");
    }
    return elasticSearchService.scanDocumentIds();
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

  private Set<Integer> publishedIds() {
    Set<Integer> published = new TreeSet<>();
    datasetDAO.findIndexStates().stream()
        .filter(PublicationCheck.IndexState::indexed)
        .forEach(state -> published.add(state.datasetId()));
    return published;
  }

  private static List<String> extra(Collection<String> documentIds, Set<Integer> published) {
    return new TreeSet<>(documentIds)
        .stream()
            .filter(
                id -> {
                  Integer datasetId = PublicationCheck.datasetId(id);
                  return datasetId == null || !published.contains(datasetId);
                })
            .toList();
  }

  private static ElasticSearchRestore.Prune incomplete(
      String problem, List<String> deleted, List<String> notDeleted) {
    return new ElasticSearchRestore.Prune(
        false, problem, deleted, notDeleted, List.of(), List.of(), false);
  }

  private static List<Integer> sorted(Set<Integer> ids) {
    return ids.stream().sorted().toList();
  }
}
