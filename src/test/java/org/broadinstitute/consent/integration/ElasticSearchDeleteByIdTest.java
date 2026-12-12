package org.broadinstitute.consent.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import org.broadinstitute.consent.http.configurations.ElasticSearchConfiguration;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.broadinstitute.consent.http.service.ElasticSearchService;
import org.broadinstitute.consent.http.service.OntologyService;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.elasticsearch.client.Request;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A removal must delete the document that the bulk send wrote, even before a refresh. */
@DisplayName("Dataset removal deletes the document by id")
class ElasticSearchDeleteByIdTest extends ElasticSearchContainerTests {

  /** The index the bulk header names, whatever the configured index name. */
  private static final String DOCUMENTS = "dataset";

  /** A configured name that differs from the bulk header's, as it can in a deployment. */
  private static final String CONFIGURED = "dataset-search";

  /** The service with search row writes on. */
  private static ElasticSearchService service(DatasetDAO datasetDAO) {
    Jdbi jdbi = mock(Jdbi.class);
    when(jdbi.onDemand(DatasetDAO.class)).thenReturn(datasetDAO);
    when(jdbi.onDemand(StudyDAO.class)).thenReturn(mock(StudyDAO.class));
    ElasticSearchConfiguration config = mock(ElasticSearchConfiguration.class);
    when(config.getDatasetIndexName()).thenReturn(CONFIGURED);
    return new ElasticSearchService(
        jdbi,
        mock(DatasetServiceDAO.class),
        restClient(),
        config,
        mock(OntologyService.class),
        new AssetDataUse(null),
        true);
  }

  @Test
  void aRemovalDeletesTheSentDocumentBeforeARefresh() throws Exception {
    recreateIndex(
        DOCUMENTS,
        """
        {"settings":{"number_of_shards":1,"number_of_replicas":0,"refresh_interval":"-1"}}
        """);
    DatasetDAO datasetDAO = mock(DatasetDAO.class);
    Instant boundary = Instant.parse("2026-12-11T12:00:00Z");
    when(datasetDAO.currentDatabaseTime()).thenReturn(boundary);
    ElasticSearchService service = service(datasetDAO);
    DatasetTerm term = new DatasetTerm();
    term.setDatasetId(7);
    try (var sent = service.indexDatasetTerms(List.of(term))) {
      assertEquals(200, sent.getStatus());
    }
    assertEquals(0, hits(), "a search must not see the document before a refresh");

    try (var response = service.deleteIndex(7, 1)) {
      assertEquals(200, response.getStatus());
    }

    verify(datasetDAO).clearDatasetIndexConfirmed(7, boundary);
    assertEquals(0, hits(), "the delete refreshes, so a search no longer sees the document");
    Request get = new Request("GET", "/%s/_doc/7".formatted(DOCUMENTS));
    get.addParameter("ignore", "404");
    assertEquals(404, statusOf(get));

    try (var again = service.deleteIndex(7, 1)) {
      assertEquals(200, again.getStatus(), "a second removal finds no document");
    }
    verify(datasetDAO, times(2)).clearDatasetIndexConfirmed(7, boundary);
  }

  @Test
  void aRemovalAnswersAnErrorStatusWithElasticsearchsBody() throws Exception {
    recreateIndex(DOCUMENTS, "{\"settings\":{\"number_of_shards\":1,\"number_of_replicas\":0}}");
    statusOf(new Request("POST", "/%s/_close".formatted(DOCUMENTS)));

    try (var response = service(mock(DatasetDAO.class)).deleteIndex(7, 1)) {
      assertEquals(500, response.getStatus());
      assertTrue(String.valueOf(response.getEntity()).contains("index_closed_exception"));
    }
  }

  private static int hits() throws Exception {
    return jsonResponse(new Request("GET", "/%s/_search".formatted(DOCUMENTS)))
        .getAsJsonObject("hits")
        .getAsJsonObject("total")
        .get("value")
        .getAsInt();
  }
}
