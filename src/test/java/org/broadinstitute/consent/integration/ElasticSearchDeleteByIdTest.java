package org.broadinstitute.consent.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import org.apache.http.entity.ContentType;
import org.apache.http.nio.entity.NStringEntity;
import org.broadinstitute.consent.http.configurations.ElasticSearchConfiguration;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.service.ElasticSearchService;
import org.broadinstitute.consent.http.service.OntologyService;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.elasticsearch.client.Request;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** A removal must delete a document that Elasticsearch has not refreshed yet. */
@DisplayName("Dataset removal deletes the document by id")
class ElasticSearchDeleteByIdTest extends ElasticSearchContainerTests {

  private static final String INDEX = "delete-by-id";
  private static final String CLOSED = "delete-by-id-closed";

  /** The service with search row writes on, against {@code index}. */
  private static ElasticSearchService service(String index, DatasetDAO datasetDAO) {
    Jdbi jdbi = mock(Jdbi.class);
    when(jdbi.onDemand(DatasetDAO.class)).thenReturn(datasetDAO);
    when(jdbi.onDemand(StudyDAO.class)).thenReturn(mock(StudyDAO.class));
    ElasticSearchConfiguration config = mock(ElasticSearchConfiguration.class);
    when(config.getDatasetIndexName()).thenReturn(index);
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
  void aRemovalDeletesADocumentElasticsearchHasNotRefreshed() throws Exception {
    recreateIndex(
        INDEX,
        """
        {"settings":{"number_of_shards":1,"number_of_replicas":0,"refresh_interval":"-1"}}
        """);
    Request put = new Request("PUT", "/%s/_doc/7".formatted(INDEX));
    put.setEntity(new NStringEntity("{\"datasetId\":7}", ContentType.APPLICATION_JSON));
    restClient().performRequest(put);
    assertEquals(0, hits(), "a search must not see the document before a refresh");

    DatasetDAO datasetDAO = mock(DatasetDAO.class);
    Instant boundary = Instant.parse("2026-12-11T12:00:00Z");
    when(datasetDAO.currentDatabaseTime()).thenReturn(boundary);
    ElasticSearchService service = service(INDEX, datasetDAO);

    try (var response = service.deleteIndex(7, 1)) {
      assertEquals(200, response.getStatus());
    }

    verify(datasetDAO).clearDatasetIndexConfirmed(7, boundary);
    statusOf(new Request("POST", "/%s/_refresh".formatted(INDEX)));
    assertEquals(0, hits());
    Request get = new Request("GET", "/%s/_doc/7".formatted(INDEX));
    get.addParameter("ignore", "404");
    assertEquals(404, statusOf(get));

    try (var again = service.deleteIndex(7, 1)) {
      assertEquals(200, again.getStatus(), "a second removal finds no document");
    }
    verify(datasetDAO, times(2)).clearDatasetIndexConfirmed(7, boundary);
  }

  @Test
  void aRemovalAnswersAnErrorStatusWithElasticsearchsBody() throws Exception {
    recreateIndex(CLOSED, "{\"settings\":{\"number_of_shards\":1,\"number_of_replicas\":0}}");
    statusOf(new Request("POST", "/%s/_close".formatted(CLOSED)));

    try (var response = service(CLOSED, mock(DatasetDAO.class)).deleteIndex(7, 1)) {
      assertEquals(500, response.getStatus());
      assertTrue(String.valueOf(response.getEntity()).contains("index_closed_exception"));
    }
  }

  private static int hits() throws Exception {
    return jsonResponse(new Request("GET", "/%s/_search".formatted(INDEX)))
        .getAsJsonObject("hits")
        .getAsJsonObject("total")
        .get("value")
        .getAsInt();
  }
}
