package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.Date;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.ElasticSearchRestore;
import org.broadinstitute.consent.http.models.User;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ElasticSearchRestoreServiceTest {

  @Mock private Jdbi jdbi;
  @Mock private DatasetSearchDocumentDAO searchDocumentDAO;
  @Mock private ElasticSearchService elasticSearchService;

  private final User admin = new User(1, "admin@test.com", "Admin", new Date());

  @BeforeEach
  void setUp() {
    when(jdbi.onDemand(DatasetSearchDocumentDAO.class)).thenReturn(searchDocumentDAO);
  }

  private ElasticSearchRestoreService service(boolean indexingDisabled, boolean rowWrites) {
    return new ElasticSearchRestoreService(jdbi, elasticSearchService, indexingDisabled, rowWrites);
  }

  private ElasticSearchRestoreService service() {
    return service(false, true);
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
    verifyNoInteractions(elasticSearchService, searchDocumentDAO);
  }

  // With row writes off, a send would stamp indexed_date on what it sends.
  @Test
  void testRefusedWhileSearchRowWritesAreOff() {
    ElasticSearchRestoreService rowWritesOff = service(false, false);

    assertThrows(ConsentConflictException.class, () -> rowWritesOff.send(admin, 0, 10));
    verifyNoInteractions(elasticSearchService, searchDocumentDAO);
  }
}
