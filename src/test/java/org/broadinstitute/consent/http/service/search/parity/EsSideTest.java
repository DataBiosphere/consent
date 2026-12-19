package org.broadinstitute.consent.http.service.search.parity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.models.DashboardSummary.DataLibrary;
import org.junit.jupiter.api.Test;

class EsSideTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
  }

  private static final String DATASETS = "{\"view\":\"datasets\"}";

  @Test
  void readsTheStudyIdOfAStudyPageBody() throws Exception {
    String raw =
        "{\"hits\":{\"total\":{\"value\":1},\"hits\":[{\"_id\":\"101\"}]},"
            + "\"aggregations\":{\"study_details\":{\"hits\":{\"hits\":"
            + "[{\"_source\":{\"study\":{\"studyId\":7}}}]}}}}";
    SideResult r =
        EsSide.read(
            raw,
            json("{\"view\":\"studies\",\"scope\":{\"studyId\":7}}"),
            json("{\"aggs\":{\"study_details\":{\"top_hits\":{\"size\":1}}}}"));
    assertEquals(List.of("7"), r.ids());
  }

  @Test
  void readsTheDirectTotalsOfTheCountsView() throws Exception {
    String raw =
        "{\"hits\":{\"total\":{\"value\":5},\"hits\":[]},\"aggregations\":{"
            + "\"total_studies\":{\"value\":3},\"datasets_count\":{\"doc_count\":5},"
            + "\"studies\":{\"buckets\":[{\"key\":7,\"doc_count\":5}]}}}";
    SideResult r = EsSide.read(raw, json("{\"view\":\"counts\"}"), json("{}"));
    assertEquals(Map.of("studies", 3L, "datasets", 5L), r.counts());
    assertTrue(r.ids().isEmpty());
    assertTrue(r.facets().isEmpty());
  }

  @Test
  void readsIdsTotalAndFacets() throws Exception {
    String raw =
        "{\"hits\":{\"total\":{\"value\":2},\"hits\":[{\"_id\":\"7\"},{\"_id\":\"9\"}]},"
            + "\"aggregations\":{\"dac\":{\"buckets\":[{\"key\":\"Broad DAC\",\"doc_count\":2}]}}}";
    // the aggregation field is read from the request body, so it is given in the typed node
    SideResult r =
        EsSide.read(
            raw,
            json(DATASETS),
            json("{\"aggs\":{\"dac\":{\"terms\":{\"field\":\"dac.dacName.keyword\"}}}}"));
    assertEquals(List.of("7", "9"), r.ids());
    assertEquals(2L, r.total());
    assertEquals(Map.of("dac", Map.of("Broad DAC", 2L)), r.facets());
    assertEquals(false, r.totalIsLowerBound());
  }

  @Test
  void readsTheRelationOfTheTotal() throws Exception {
    String capped = "{\"hits\":{\"total\":{\"value\":10000,\"relation\":\"gte\"},\"hits\":[]}}";
    String exact = "{\"hits\":{\"total\":{\"value\":10000,\"relation\":\"eq\"},\"hits\":[]}}";

    assertEquals(true, EsSide.read(capped, json(DATASETS), json("{}")).totalIsLowerBound());
    assertEquals(false, EsSide.read(exact, json(DATASETS), json("{}")).totalIsLowerBound());
  }

  @Test
  void bodyWithoutAggsGivesNoFacets() throws Exception {
    SideResult r =
        EsSide.read(
            "{\"hits\":{\"total\":{\"value\":1},\"hits\":[{\"_id\":\"3\"}]}}",
            json(DATASETS),
            json("{}"));
    assertTrue(r.facets().isEmpty());
    assertEquals(List.of("3"), r.ids());
  }

  @Test
  void nonIntegerIdThrows() throws Exception {
    assertThrows(
        IllegalStateException.class,
        () ->
            EsSide.read(
                "{\"hits\":{\"total\":{\"value\":1},\"hits\":[{\"_id\":\"abc\"}]}}",
                json(DATASETS),
                json("{}")));
  }

  @Test
  void readsStudyIdsFromCompositeBuckets() throws Exception {
    String raw =
        "{\"hits\":{\"total\":{\"value\":9},\"hits\":[]},\"aggregations\":{\"studies\":"
            + "{\"buckets\":[{\"key\":{\"study_id\":4},\"doc_count\":1},"
            + "{\"key\":{\"study_id\":2},\"doc_count\":1}]},"
            + "\"total_studies\":{\"value\":2}}}";
    SideResult r = EsSide.read(raw, json("{\"view\":\"studies\"}"), json("{}"));
    assertEquals(List.of("4", "2"), r.ids());
    assertEquals(2L, r.total());
    assertTrue(r.facets().isEmpty());
  }

  @Test
  void readsStudyIdsFromTermsBucketsWithoutTotal() throws Exception {
    String raw =
        "{\"hits\":{\"hits\":[]},\"aggregations\":{\"studies\":"
            + "{\"buckets\":[{\"key\":\"05\",\"doc_count\":1}]}}}";
    SideResult r = EsSide.read(raw, json("{\"view\":\"studies\"}"), json("{}"));
    assertEquals(List.of("5"), r.ids());
    assertEquals(null, r.total());
  }

  @Test
  void readsTheNumericTotalAndNormalisesIds() throws Exception {
    SideResult r =
        EsSide.read(
            "{\"hits\":{\"total\":2,\"hits\":[{\"_id\":\"007\"},{\"_id\":\"+9\"}]}}",
            json(DATASETS),
            json("{}"));
    assertEquals(2L, r.total());
    assertEquals(List.of("7", "9"), r.ids());
  }

  @Test
  void wrapsASortThatIsNotAnArray() throws Exception {
    JsonNode body = json("{\"sort\":{\"participantCount\":{\"order\":\"desc\"}}}");
    assertEquals(
        json("[{\"participantCount\":{\"order\":\"desc\"}},{\"datasetId\":{\"order\":\"asc\"}}]"),
        EsSide.withTieBreak(body, json(DATASETS)).get("sort"));
  }

  @Test
  void unknownAggregationFieldIsKeyedByItsName() throws Exception {
    String raw =
        "{\"hits\":{\"total\":{\"value\":0},\"hits\":[]},\"aggregations\":{\"odd\":"
            + "{\"buckets\":[{\"key\":\"x\",\"doc_count\":1}]}}}";
    SideResult r =
        EsSide.read(
            raw,
            json(DATASETS),
            json("{\"aggs\":{\"odd\":{\"terms\":{\"field\":\"nope.keyword\"}}}}"));
    assertEquals(Map.of("odd", Map.of("x", 1L)), r.facets());
  }

  @Test
  void addsTheTypedSortAndTheTieBreak() throws Exception {
    JsonNode typed =
        json("{\"view\":\"datasets\",\"sort\":{\"key\":\"datasetName\",\"order\":\"asc\"}}");
    JsonNode body = json("{\"from\":0,\"size\":25}");
    assertEquals(
        json("[{\"datasetName.keyword\":{\"order\":\"asc\"}},{\"datasetId\":{\"order\":\"asc\"}}]"),
        EsSide.withTieBreak(body, typed).get("sort"));
  }

  @Test
  void keepsAnExistingSortAndAddsOnlyTheTieBreak() throws Exception {
    JsonNode typed =
        json("{\"view\":\"datasets\",\"sort\":{\"key\":\"datasetName\",\"order\":\"asc\"}}");
    JsonNode body = json("{\"sort\":[{\"participantCount\":{\"order\":\"desc\"}}]}");
    assertEquals(
        json("[{\"participantCount\":{\"order\":\"desc\"}},{\"datasetId\":{\"order\":\"asc\"}}]"),
        EsSide.withTieBreak(body, typed).get("sort"));
  }

  @Test
  void readsDashboardValue() {
    SideResult r = EsSide.readDashboard(new DataLibrary(1, 2, 3, 4));
    assertEquals(2L, r.counts().get("dataLibrary.datasets"));
  }
}
