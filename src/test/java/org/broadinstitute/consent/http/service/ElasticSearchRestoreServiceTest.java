package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Date;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.ElasticSearchRestore;
import org.broadinstitute.consent.http.models.PublicationCheck.DocumentScan;
import org.broadinstitute.consent.http.models.PublicationCheck.IndexState;
import org.broadinstitute.consent.http.models.User;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ElasticSearchRestoreServiceTest {

  @Mock private Jdbi jdbi;
  @Mock private DatasetDAO datasetDAO;
  @Mock private DatasetSearchDocumentDAO searchDocumentDAO;
  @Mock private ElasticSearchService elasticSearchService;

  private final User admin = new User(1, "admin@test.com", "Admin", new Date());

  @BeforeEach
  void setUp() {
    when(jdbi.onDemand(DatasetDAO.class)).thenReturn(datasetDAO);
    when(jdbi.onDemand(DatasetSearchDocumentDAO.class)).thenReturn(searchDocumentDAO);
  }

  private ElasticSearchRestoreService service(boolean indexingDisabled, boolean rowWrites) {
    return new ElasticSearchRestoreService(jdbi, elasticSearchService, indexingDisabled, rowWrites);
  }

  private ElasticSearchRestoreService service() {
    return service(false, true);
  }

  private static IndexState published(int datasetId) {
    return new IndexState(datasetId, true, true, false);
  }

  private static IndexState removed(int datasetId) {
    return new IndexState(datasetId, false, false, true);
  }

  @Test
  void testSendReportsADatasetRemovedBeforeTheSendAsSkipped() {
    when(searchDocumentDAO.findPublishedDatasetIds(0, 3)).thenReturn(List.of(1, 2, 3));
    when(elasticSearchService.reindexIndexedDatasets(List.of(1, 2)))
        .thenReturn(new ElasticSearchService.Reindex(Set.of(1), Set.of()));

    ElasticSearchRestore.Page page = service().send(admin, 0, 2);

    assertEquals(new ElasticSearchRestore.Page(1, List.of(2), List.of(), 2), page);
  }

  @Test
  void testSendReportsRejectedDatasetsOnTheLastPage() {
    when(searchDocumentDAO.findPublishedDatasetIds(2, 3)).thenReturn(List.of(4, 5));
    when(elasticSearchService.reindexIndexedDatasets(List.of(4, 5)))
        .thenReturn(new ElasticSearchService.Reindex(Set.of(4, 5), Set.of(5)));

    ElasticSearchRestore.Page page = service().send(admin, 2, 2);

    assertEquals(new ElasticSearchRestore.Page(1, List.of(), List.of(5), null), page);
  }

  @Test
  void testAPageThatFailedWholeIsSentAgainOneDatasetAtATime() {
    when(searchDocumentDAO.findPublishedDatasetIds(0, 4)).thenReturn(List.of(1, 2, 3));
    when(elasticSearchService.reindexIndexedDatasets(List.of(1, 2, 3)))
        .thenReturn(new ElasticSearchService.Reindex(Set.of(1, 2, 3), Set.of(1, 2, 3)));
    when(elasticSearchService.reindexIndexedDatasets(List.of(1)))
        .thenReturn(new ElasticSearchService.Reindex(Set.of(1), Set.of()));
    when(elasticSearchService.reindexIndexedDatasets(List.of(2)))
        .thenReturn(new ElasticSearchService.Reindex(Set.of(2), Set.of(2)));
    when(elasticSearchService.reindexIndexedDatasets(List.of(3)))
        .thenReturn(new ElasticSearchService.Reindex(Set.of(), Set.of()));

    ElasticSearchRestore.Page page = service().send(admin, 0, 3);

    assertEquals(new ElasticSearchRestore.Page(1, List.of(3), List.of(2), null), page);
  }

  @Test
  void testAPageWhoseRequestGotNoAnswerIsNotSentAgain() {
    when(searchDocumentDAO.findPublishedDatasetIds(0, 3)).thenReturn(List.of(1, 2));
    when(elasticSearchService.reindexIndexedDatasets(List.of(1, 2)))
        .thenReturn(new ElasticSearchService.Reindex(Set.of(1, 2), Set.of(1, 2), true));

    ElasticSearchRestore.Page page = service().send(admin, 0, 2);

    assertEquals(new ElasticSearchRestore.Page(0, List.of(), List.of(1, 2), null), page);
    verify(elasticSearchService, never()).reindexIndexedDatasets(List.of(1));
  }

  @Test
  void testSendRefusesALimitBelowOne() {
    ElasticSearchRestoreService service = service();

    assertThrows(IllegalArgumentException.class, () -> service.send(admin, 0, 0));
    verifyNoInteractions(elasticSearchService, searchDocumentDAO);
  }

  @Test
  void testRefusedWhileIndexingIsDisabled() {
    ElasticSearchRestoreService disabled = service(true, true);

    assertThrows(ConsentConflictException.class, () -> disabled.send(admin, 0, 10));
    assertThrows(ConsentConflictException.class, () -> disabled.prune(admin));
    verifyNoInteractions(elasticSearchService, searchDocumentDAO);
  }

  // With row writes off, a send would stamp indexed_date on what it sends.
  @Test
  void testRefusedWhileSearchRowWritesAreOff() {
    ElasticSearchRestoreService rowWritesOff = service(false, false);

    assertThrows(ConsentConflictException.class, () -> rowWritesOff.send(admin, 0, 10));
    assertThrows(ConsentConflictException.class, () -> rowWritesOff.prune(admin));
    verifyNoInteractions(elasticSearchService, searchDocumentDAO);
  }

  @Test
  void testPruneDeletesARemovedDatasetAndAStrayDocument() throws IOException {
    when(elasticSearchService.scanDocumentIds())
        .thenReturn(new DocumentScan(List.of("1", "2", "stray"), null))
        .thenReturn(new DocumentScan(List.of("1"), null));
    when(datasetDAO.findIndexStates()).thenReturn(List.of(published(1), removed(2)));
    when(elasticSearchService.deleteExtraDocument("2")).thenReturn(true);
    when(elasticSearchService.deleteExtraDocument("stray")).thenReturn(true);

    ElasticSearchRestore.Prune prune = service().prune(admin);

    assertEquals(
        new ElasticSearchRestore.Prune(
            true, null, List.of("2", "stray"), List.of(), List.of(), List.of(), true),
        prune);
    verify(elasticSearchService, never()).deleteExtraDocument("1");
  }

  @Test
  void testPruneReportsAFailedDeleteAndAMissingDocument() throws IOException {
    when(elasticSearchService.scanDocumentIds())
        .thenReturn(new DocumentScan(List.of("2"), null))
        .thenReturn(new DocumentScan(List.of("2"), null));
    when(datasetDAO.findIndexStates()).thenReturn(List.of(published(1), removed(2)));
    when(elasticSearchService.deleteExtraDocument("2")).thenThrow(new IOException("refused"));

    ElasticSearchRestore.Prune prune = service().prune(admin);

    assertTrue(prune.complete());
    assertEquals(List.of("2"), prune.notDeleted());
    assertEquals(List.of(1), prune.missing());
    assertEquals(List.of("2"), prune.extra());
    assertFalse(prune.idsMatch());
  }

  @Test
  void testPruneDeletesNothingWhenTheScanIsIncomplete() {
    when(elasticSearchService.scanDocumentIds())
        .thenReturn(new DocumentScan(List.of("2"), "An Elasticsearch shard failed"));

    ElasticSearchRestore.Prune prune = service().prune(admin);

    assertFalse(prune.complete());
    assertEquals("An Elasticsearch shard failed", prune.problem());
    assertFalse(prune.idsMatch());
    verify(elasticSearchService, times(1)).scanDocumentIds();
    verifyNoInteractions(datasetDAO);
  }

  @Test
  void testPruneDoesNotMatchWhenTheSecondScanIsIncomplete() throws IOException {
    when(elasticSearchService.scanDocumentIds())
        .thenReturn(new DocumentScan(List.of("2"), null))
        .thenReturn(new DocumentScan(List.of(), "Read 0 of 1 documents"));
    when(datasetDAO.findIndexStates()).thenReturn(List.of(published(1), removed(2)));
    when(elasticSearchService.deleteExtraDocument("2")).thenReturn(true);

    ElasticSearchRestore.Prune prune = service().prune(admin);

    assertFalse(prune.complete());
    assertEquals(List.of("2"), prune.deleted());
    assertFalse(prune.idsMatch());
  }

  @Test
  void testPruneRefusesToDeleteEveryDocumentWhenNothingIsPublished() throws IOException {
    when(elasticSearchService.scanDocumentIds()).thenReturn(new DocumentScan(List.of("2"), null));
    when(datasetDAO.findIndexStates()).thenReturn(List.of(removed(2)));
    ElasticSearchRestoreService service = service();

    assertThrows(ConsentConflictException.class, () -> service.prune(admin));
    verify(elasticSearchService, never()).deleteExtraDocument("2");
  }

  @Test
  void testPruneKeepsTheDeletedIdsWhenThePublishedSetCannotBeReadAgain() throws IOException {
    when(elasticSearchService.scanDocumentIds())
        .thenReturn(new DocumentScan(List.of("1", "2"), null))
        .thenReturn(new DocumentScan(List.of("1"), null));
    when(datasetDAO.findIndexStates())
        .thenReturn(List.of(published(1), removed(2)))
        .thenThrow(new IllegalStateException("down"));
    when(elasticSearchService.deleteExtraDocument("2")).thenReturn(true);

    ElasticSearchRestore.Prune prune = service().prune(admin);

    assertFalse(prune.complete());
    assertEquals("The published set could not be read", prune.problem());
    assertEquals(List.of("2"), prune.deleted());
  }

  @Test
  void testPruneDeletesNothingWhenTheRefreshFails() throws IOException {
    doThrow(new IOException("refused")).when(elasticSearchService).refreshIndex();

    ElasticSearchRestore.Prune prune = service().prune(admin);

    assertFalse(prune.complete());
    assertEquals("The Elasticsearch refresh failed", prune.problem());
    verify(elasticSearchService, never()).scanDocumentIds();
    verifyNoInteractions(datasetDAO);
  }

  @Test
  void testPruneRefreshesTheIndexBeforeEachScan() throws IOException {
    when(elasticSearchService.scanDocumentIds()).thenReturn(new DocumentScan(List.of("1"), null));
    when(datasetDAO.findIndexStates()).thenReturn(List.of(published(1)));

    service().prune(admin);

    InOrder order = inOrder(elasticSearchService);
    order.verify(elasticSearchService).refreshIndex();
    order.verify(elasticSearchService).scanDocumentIds();
    order.verify(elasticSearchService).refreshIndex();
    order.verify(elasticSearchService).scanDocumentIds();
  }

  @Test
  void testPruneOfAnEmptyIndexWithNothingPublishedMatches() {
    when(elasticSearchService.scanDocumentIds()).thenReturn(new DocumentScan(List.of(), null));
    when(datasetDAO.findIndexStates()).thenReturn(List.of());

    ElasticSearchRestore.Prune prune = service().prune(admin);

    assertTrue(prune.complete());
    assertTrue(prune.idsMatch());
  }

  @Test
  void testPruneReportsAnUnconfirmedDeleteAsAnExtraDocument() throws IOException {
    when(elasticSearchService.scanDocumentIds())
        .thenReturn(new DocumentScan(List.of("1", "2"), null));
    when(datasetDAO.findIndexStates()).thenReturn(List.of(published(1), removed(2)));
    when(elasticSearchService.deleteExtraDocument("2")).thenReturn(false);

    ElasticSearchRestore.Prune prune = service().prune(admin);

    assertEquals(
        new ElasticSearchRestore.Prune(
            true, null, List.of(), List.of("2"), List.of(), List.of("2"), false),
        prune);
  }
}
