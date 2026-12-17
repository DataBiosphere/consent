package org.broadinstitute.consent.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.configurations.ElasticSearchConfiguration;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.broadinstitute.consent.http.models.elastic_search.StudyTerm;
import org.broadinstitute.consent.http.service.ElasticSearchService;
import org.broadinstitute.consent.http.service.OntologyService;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.elasticsearch.client.ResponseException;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Prod's dataset index typed the published date as a date, from the first value it saw. */
@DisplayName("A PubMed published date indexes into a date-typed field")
class ElasticSearchPublishedDateTest extends ElasticSearchContainerTests {

  private static final String INDEX = "dataset";

  private static ElasticSearchService service() {
    Jdbi jdbi = mock(Jdbi.class);
    when(jdbi.onDemand(DatasetDAO.class)).thenReturn(mock(DatasetDAO.class));
    when(jdbi.onDemand(StudyDAO.class)).thenReturn(mock(StudyDAO.class));
    ElasticSearchConfiguration config = mock(ElasticSearchConfiguration.class);
    when(config.getDatasetIndexName()).thenReturn(INDEX);
    return new ElasticSearchService(
        jdbi,
        mock(DatasetServiceDAO.class),
        restClient(),
        config,
        mock(OntologyService.class),
        new AssetDataUse(null),
        true);
  }

  private static DatasetTerm term(int datasetId, String publishedDate) {
    StudyTerm study = new StudyTerm();
    study.setAssets(Map.of("publications", List.of(Map.of("publishedDate", publishedDate))));
    DatasetTerm term = new DatasetTerm();
    term.setDatasetId(datasetId);
    term.setStudy(study);
    return term;
  }

  @Test
  void aPubMedDateIndexesAfterAnIsoDateTypedTheField() throws Exception {
    recreateIndex(INDEX, "{\"settings\":{\"number_of_shards\":1,\"number_of_replicas\":0}}");
    ElasticSearchService service = service();
    try (var first = service.indexDatasetTerms(List.of(term(1, "2012-06-28")))) {
      assertEquals(200, first.getStatus());
    }
    ResponseException unnormalized =
        assertThrows(
            ResponseException.class,
            () ->
                indexDocument(
                    INDEX,
                    "0",
                    "{\"study\":{\"assets\":{\"publications\":[{\"publishedDate\":\"2012 May\"}]}}}"),
            "the field must be a date, as in prod");
    String reason =
        JsonParser.parseString(ElasticSearchTestCluster.bodyOf(unnormalized))
            .getAsJsonObject()
            .getAsJsonObject("error")
            .get("reason")
            .getAsString();
    assertTrue(
        reason.matches(
            "\\[\\d+:\\d+] failed to parse field \\[study\\.assets\\.publications\\.publishedDate] .*"),
        "the rejection log reads the field name from the start of this text: " + reason);

    try (var response =
        service.indexDatasetTerms(
            List.of(
                term(2, "2012 May"),
                term(3, "2017 Dec 04"),
                term(4, "2012 Spring"),
                term(5, "2012-06-28T10:15:30.")))) {
      assertEquals(200, response.getStatus());
    }
  }
}
