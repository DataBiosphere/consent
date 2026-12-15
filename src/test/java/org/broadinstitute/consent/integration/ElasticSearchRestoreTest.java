package org.broadinstitute.consent.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.broadinstitute.consent.http.configurations.ElasticSearchConfiguration;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.ElasticSearchRestore;
import org.broadinstitute.consent.http.models.PublicationCheck.IndexState;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.ElasticSearchRestoreService;
import org.broadinstitute.consent.http.service.ElasticSearchService;
import org.broadinstitute.consent.http.service.OntologyService;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** The prune of a rollback deletes what an admin removed, against a real cluster. */
@DisplayName("A rollback prune leaves only the published set in the index")
class ElasticSearchRestoreTest extends ElasticSearchContainerTests {

  /** The index the bulk header names, which the scan reads when configured with this name. */
  private static final String DOCUMENTS = "dataset";

  private final User admin = new User(1, "admin@test.com", "Admin", new Date());

  private static ElasticSearchRestoreService restore(DatasetDAO datasetDAO) {
    Jdbi jdbi = mock(Jdbi.class);
    when(jdbi.onDemand(DatasetDAO.class)).thenReturn(datasetDAO);
    when(jdbi.onDemand(StudyDAO.class)).thenReturn(mock(StudyDAO.class));
    when(jdbi.onDemand(DatasetSearchDocumentDAO.class))
        .thenReturn(mock(DatasetSearchDocumentDAO.class));
    ElasticSearchConfiguration config = mock(ElasticSearchConfiguration.class);
    when(config.getDatasetIndexName()).thenReturn(DOCUMENTS);
    ElasticSearchService service =
        new ElasticSearchService(
            jdbi,
            mock(DatasetServiceDAO.class),
            restClient(),
            config,
            mock(OntologyService.class),
            new AssetDataUse(null),
            true);
    return new ElasticSearchRestoreService(jdbi, service, false, true);
  }

  @Test
  void aPruneDeletesARemovedDatasetAndAStrayDocument() throws Exception {
    recreateIndex(DOCUMENTS, "{\"settings\":{\"number_of_shards\":1,\"number_of_replicas\":0}}");
    indexDocument(DOCUMENTS, "1", "{\"datasetId\": 1}");
    indexDocument(DOCUMENTS, "2", "{\"datasetId\": 2}");
    indexDocument(DOCUMENTS, "stray-doc", "{}");
    DatasetDAO datasetDAO = mock(DatasetDAO.class);
    Instant boundary = Instant.parse("2026-12-14T12:00:00Z");
    when(datasetDAO.currentDatabaseTime()).thenReturn(boundary);
    when(datasetDAO.findIndexStates())
        .thenReturn(
            List.of(new IndexState(1, true, true, false), new IndexState(2, false, true, true)));

    ElasticSearchRestore.Prune prune = restore(datasetDAO).prune(admin);

    assertEquals(
        new ElasticSearchRestore.Prune(
            true, null, List.of("2", "stray-doc"), List.of(), List.of(), List.of(), true),
        prune);
    verify(datasetDAO).clearDatasetIndexConfirmed(2, boundary);
    verify(datasetDAO, never()).clearDatasetIndexConfirmed(eq(1), any());
  }

  @Test
  void aPruneReportsAPublishedDatasetWithNoDocument() throws Exception {
    recreateIndex(DOCUMENTS, "{\"settings\":{\"number_of_shards\":1,\"number_of_replicas\":0}}");
    indexDocument(DOCUMENTS, "1", "{\"datasetId\": 1}");
    DatasetDAO datasetDAO = mock(DatasetDAO.class);
    when(datasetDAO.findIndexStates())
        .thenReturn(
            List.of(new IndexState(1, true, true, false), new IndexState(3, true, false, false)));

    ElasticSearchRestore.Prune prune = restore(datasetDAO).prune(admin);

    assertTrue(prune.complete());
    assertEquals(List.of(3), prune.missing());
    assertFalse(prune.idsMatch());
  }
}
