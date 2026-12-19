package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.ws.rs.BadRequestException;
import java.io.IOException;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.broadinstitute.consent.http.models.DashboardSummary.DataLibrary;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.Rows;
import org.broadinstitute.consent.http.service.search.parity.PairResult;
import org.broadinstitute.consent.http.service.search.parity.PairStatus;
import org.broadinstitute.consent.http.service.search.parity.ParityBindings;
import org.broadinstitute.consent.http.service.search.parity.ReplayReport;
import org.broadinstitute.consent.http.service.search.parity.ReplayRequest;
import org.broadinstitute.consent.http.service.search.parity.RuleContext;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog.Pair;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SearchParityReplayServiceTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String ES_RESPONSE =
      "{\"hits\":{\"total\":{\"value\":1},\"hits\":[{\"_id\":\"7\"}]}}";

  private final ElasticSearchService es = mock(ElasticSearchService.class);
  private final TypedSearchService typed = mock(TypedSearchService.class);
  private final DashboardSearchService esDashboards = mock(DashboardSearchService.class);
  private final DashboardSearchService pgDashboards = mock(DashboardSearchService.class);

  /** A rule context that explains nothing. */
  private static final class NoRules implements RuleContext {
    @Override
    public Set<Integer> nonPublicStudiesWithGrant(SearchCaller c, Collection<Integer> ids) {
      return Set.of();
    }

    @Override
    public Set<Integer> datasetsOfCustodianOrCreator(SearchCaller c, Collection<Integer> ids) {
      return Set.of();
    }

    @Override
    public boolean isNonPublicWithoutGrant(
        SearchCaller c, String view, String projection, JsonNode scope) {
      return false;
    }

    @Override
    public Set<Integer> datasetsMatchingOnlyAsWords(
        String key, List<String> values, Collection<Integer> ids) {
      return Set.of();
    }

    @Override
    public Set<Integer> datasetsMatchingAssetValuePartly(JsonNode filter, Collection<Integer> ids) {
      return Set.of();
    }

    @Override
    public long submissionTotalOnlyAsCustodian(SearchCaller c) {
      return 0;
    }

    @Override
    public Map<Integer, Set<Integer>> publishedDatasetsOfStudies(Collection<Integer> studyIds) {
      return Map.of();
    }
  }

  private SearchParityReplayService service;

  private static Pair pair(String id, String nodeJson) {
    try {
      JsonNode node = MAPPER.readTree(nodeJson);
      JsonNode request = MAPPER.readTree("{\"body\":{\"query\":{\"match_all\":{}}}}");
      return new Pair("test.json", id, request, node);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static final String DATASETS_PAIR =
      "{\"id\":\"%s\",\"user\":{\"roles\":[\"ADMIN\"]},"
          + "\"typed\":{\"view\":\"datasets\",\"scope\":{\"library\":null}},"
          + "\"compare\":[\"ids\",\"total\"]}";

  private static Pair datasets(String id) {
    return pair(id, DATASETS_PAIR.formatted(id));
  }

  private static ReplayRequest all() {
    return new ReplayRequest(null, null);
  }

  private static Rows rows(int datasetId) {
    return new Rows("datasets", 1, null, List.of(Map.of("datasetId", datasetId)), Map.of());
  }

  private void serve(Pair... pairs) {
    service =
        new SearchParityReplayService(
            es, typed, esDashboards, pgDashboards, new NoRules(), () -> List.of(pairs));
  }

  @BeforeEach
  void setUp() {
    serve();
  }

  @Test
  void browserPairIsNotAvailable() {
    serve(
        pair(
            "b",
            "{\"id\":\"b\",\"browser\":{\"step\":\"x\"},\"user\":{\"roles\":[\"ADMIN\"]},"
                + "\"typed\":{\"view\":\"datasets\"}}"));
    ReplayReport report = service.replay(all(), false);
    PairResult result = report.pairs().get(0);
    assertEquals(PairStatus.NOT_AVAILABLE, result.status());
    assertEquals("browser step", result.reason());
    verifyNoInteractions(es, typed);
  }

  @Test
  void status501IsNotAvailableWithMessage() {
    serve(datasets("a"));
    when(typed.search(any(SearchCaller.class), any(byte[].class)))
        .thenThrow(TypedSearchException.viewNotAvailable("studies"));
    PairResult result = service.replay(all(), false).pairs().get(0);
    assertEquals(PairStatus.NOT_AVAILABLE, result.status());
    assertEquals("View not available: studies", result.reason());
    verifyNoInteractions(es);
  }

  @Test
  void status404GoesToComparisonAsRefused() throws IOException {
    serve(datasets("a"));
    when(typed.search(any(SearchCaller.class), any(byte[].class)))
        .thenThrow(TypedSearchException.notFound("study"));
    when(es.searchDatasetsRaw(anyString())).thenReturn(ES_RESPONSE);
    PairResult result = service.replay(all(), false).pairs().get(0);
    verify(es).searchDatasetsRaw(anyString());
    assertEquals(PairStatus.DIFFERENT, result.status());
  }

  @Test
  void timeoutIsErrorAndTheReplayContinues() throws IOException {
    serve(datasets("a"), datasets("b"));
    TypedSearchResponse ok = rows(7);
    when(typed.search(any(SearchCaller.class), any(byte[].class)))
        .thenThrow(TypedSearchException.timedOut())
        .thenReturn(ok);
    when(es.searchDatasetsRaw(anyString())).thenReturn(ES_RESPONSE);
    ReplayReport report = service.replay(all(), false);
    assertEquals(PairStatus.ERROR, report.pairs().get(0).status());
    assertEquals("TypedSearchException", report.pairs().get(0).reason());
    assertEquals(PairStatus.SAME, report.pairs().get(1).status());
  }

  @Test
  void aPartialEsResultIsErrorAndNotCompared() throws IOException {
    for (String partial :
        List.of(
            "{\"timed_out\":true,\"hits\":{\"total\":{\"value\":1},\"hits\":[{\"_id\":\"7\"}]}}",
            "{\"timed_out\":false,\"_shards\":{\"total\":2,\"failed\":1},"
                + "\"hits\":{\"total\":{\"value\":1},\"hits\":[{\"_id\":\"7\"}]}}")) {
      serve(datasets("a"));
      when(typed.search(any(SearchCaller.class), any(byte[].class))).thenReturn(rows(7));
      when(es.searchDatasetsRaw(anyString())).thenReturn(partial);

      PairResult result = service.replay(all(), false).pairs().get(0);

      assertEquals(PairStatus.ERROR, result.status(), partial);
      assertEquals("PartialEsResponseException", result.reason());
    }
  }

  @Test
  void aCompleteEsResultWithShardsIsCompared() throws IOException {
    serve(datasets("a"));
    when(typed.search(any(SearchCaller.class), any(byte[].class))).thenReturn(rows(7));
    when(es.searchDatasetsRaw(anyString()))
        .thenReturn(
            "{\"timed_out\":false,\"_shards\":{\"total\":2,\"failed\":0},"
                + "\"hits\":{\"total\":{\"value\":1},\"hits\":[{\"_id\":\"7\"}]}}");

    assertEquals(PairStatus.SAME, service.replay(all(), false).pairs().get(0).status());
  }

  @Test
  void esFailureIsErrorWithClassNameOnly() throws IOException {
    serve(datasets("a"));
    when(typed.search(any(SearchCaller.class), any(byte[].class))).thenReturn(rows(7));
    when(es.searchDatasetsRaw(anyString())).thenThrow(new IOException("secret text"));
    PairResult result = service.replay(all(), false).pairs().get(0);
    assertEquals(PairStatus.ERROR, result.status());
    assertEquals("IOException", result.reason());
  }

  @Test
  void missingBindingIsNotBoundAndNotSent() {
    serve(
        pair(
            "d",
            "{\"id\":\"d\",\"user\":{\"roles\":[\"ADMIN\"]},"
                + "\"typed\":{\"view\":\"datasets\",\"scope\":{\"dacId\":null,\"dacIds\":[3]}},"
                + "\"compare\":[\"ids\"]}"));
    PairResult result = service.replay(all(), false).pairs().get(0);
    assertEquals(PairStatus.NOT_BOUND, result.status());
    verifyNoInteractions(es, typed);
  }

  @Test
  void userBindingsRefusedUnlessAllowed() {
    serve(datasets("a"));
    ParityBindings withUser =
        new ParityBindings(Map.of("21", 5), null, null, null, null, null, null);
    ReplayRequest request = new ReplayRequest(null, withUser);
    assertThrows(BadRequestException.class, () -> service.replay(request, false));
    verifyNoInteractions(es, typed);
    // allowed: the replay runs
    when(typed.search(any(SearchCaller.class), any(byte[].class)))
        .thenThrow(TypedSearchException.viewNotAvailable("studies"));
    assertEquals(1, service.replay(request, true).pairs().size());
  }

  @Test
  void duplicateBindingValuesAreRefusedWhenTheBindingsAreBuilt() {
    // The ParityBindings constructor refuses two catalog values that bind to one value.
    assertThrows(
        IllegalArgumentException.class,
        () -> new ParityBindings(null, null, Map.of("1", 9, "2", 9), null, null, null, null));
  }

  @Test
  void filterWithNoMatchIsBadRequest() {
    serve(datasets("a"));
    assertThrows(
        BadRequestException.class,
        () -> service.replay(new ReplayRequest(List.of("zzz", "q*"), null), false));
    verifyNoInteractions(es, typed);
  }

  @Test
  void prefixFilterSelectsPairs() {
    serve(datasets("tab-one"), datasets("tab-two"), datasets("other"));
    when(typed.search(any(SearchCaller.class), any(byte[].class)))
        .thenThrow(TypedSearchException.viewNotAvailable("studies"));
    ReplayReport report = service.replay(new ReplayRequest(List.of("tab-*", "other"), null), false);
    assertEquals(
        List.of("tab-one", "tab-two", "other"),
        report.pairs().stream().map(PairResult::id).toList());
    ReplayReport prefixOnly = service.replay(new ReplayRequest(List.of("tab-*"), null), false);
    assertEquals(2, prefixOnly.pairs().size());
  }

  @Test
  void dashboardPairCallsBothProviders() {
    serve(
        pair(
            "dash",
            "{\"id\":\"dash\",\"user\":{\"roles\":[\"RESEARCHER\"]},"
                + "\"dashboard\":{\"method\":\"getDataSubmissionCount\"},\"compare\":[\"counts\"]}"));
    when(pgDashboards.getDataSubmissionCount(any(User.class))).thenReturn(4L);
    when(esDashboards.getDataSubmissionCount(any(User.class))).thenReturn(4L);
    PairResult result = service.replay(all(), false).pairs().get(0);
    assertEquals(PairStatus.SAME, result.status());
    verify(pgDashboards).getDataSubmissionCount(any(User.class));
    verify(esDashboards).getDataSubmissionCount(any(User.class));
    verifyNoInteractions(es, typed);
  }

  @Test
  void dacDashboardPassesChairFlagAndDacIds() {
    serve(
        pair(
            "dac",
            "{\"id\":\"dac\",\"user\":{\"roles\":[\"CHAIRPERSON\"],\"chairDacIds\":[3],"
                + "\"dacIds\":[3]},\"dashboard\":{\"method\":\"getDacSearchCounts\","
                + "\"isChair\":true,\"dacIds\":[3]},\"compare\":[\"counts\"]}"));
    var counts = new DashboardSearchService.DacSearchCounts(new DataLibrary(1, 2, 3, 4), 5);
    when(pgDashboards.getDacSearchCounts(any(User.class), anyBoolean(), anyList()))
        .thenReturn(counts);
    when(esDashboards.getDacSearchCounts(any(User.class), anyBoolean(), anyList()))
        .thenReturn(counts);
    ParityBindings dacs = new ParityBindings(null, null, Map.of("3", 12), null, null, null, null);
    PairResult result = service.replay(new ReplayRequest(null, dacs), false).pairs().get(0);
    assertEquals(PairStatus.SAME, result.status());
    verify(pgDashboards)
        .getDacSearchCounts(
            any(User.class),
            org.mockito.ArgumentMatchers.eq(true),
            org.mockito.ArgumentMatchers.eq(List.of(12)));
    verify(esDashboards, times(1)).getDacSearchCounts(any(User.class), anyBoolean(), anyList());
  }

  @Test
  void summaryCountsEachStatus() throws IOException {
    serve(datasets("a"), datasets("b"), datasets("c"));
    when(typed.search(any(SearchCaller.class), any(byte[].class)))
        .thenReturn(rows(7))
        .thenThrow(TypedSearchException.viewNotAvailable("studies"))
        .thenThrow(TypedSearchException.failed());
    when(es.searchDatasetsRaw(anyString())).thenReturn(ES_RESPONSE);
    ReplayReport report = service.replay(all(), false);
    assertEquals(1, report.summary().get(PairStatus.SAME));
    assertEquals(1, report.summary().get(PairStatus.NOT_AVAILABLE));
    assertEquals(1, report.summary().get(PairStatus.ERROR));
    assertEquals(0, report.summary().get(PairStatus.DIFFERENT));
    assertEquals(PairStatus.values().length, report.summary().size());
    assertFalse(report.catalogVersion().isEmpty());
  }

  @Test
  void reportJsonLeavesOutNullsAndEmptyListsWithKebabKeys() throws Exception {
    serve(datasets("a"));
    when(typed.search(any(SearchCaller.class), any(byte[].class)))
        .thenThrow(TypedSearchException.viewNotAvailable("studies"));
    JsonNode json = MAPPER.valueToTree(service.replay(all(), false));
    JsonNode pair = json.get("pairs").get(0);
    assertEquals("not-available", pair.get("status").asText());
    assertFalse(pair.has("differences"));
    assertFalse(pair.has("rules"));
    assertFalse(pair.has("changeStatus"));
    assertTrue(json.get("summary").has("not-available"));
    assertEquals(0, json.get("summary").get("same").asInt());
    assertNull(json.get("nothing"));
  }

  @Test
  void neverSendsEsBeforeTyped() throws IOException {
    serve(datasets("a"));
    when(typed.search(any(SearchCaller.class), any(byte[].class)))
        .thenThrow(TypedSearchException.viewNotAvailable("studies"));
    service.replay(all(), false);
    verify(es, never()).searchDatasetsRaw(anyString());
  }
}
