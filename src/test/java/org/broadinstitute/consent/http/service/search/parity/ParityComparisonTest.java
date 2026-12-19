package org.broadinstitute.consent.http.service.search.parity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.Bound;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog.Pair;
import org.junit.jupiter.api.Test;

class ParityComparisonTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final SearchCaller CALLER =
      new SearchCaller(
          5, "caller@example.org", Set.of(UserRoles.RESEARCHER), Set.of(), Set.of(), null);
  private static final String DATASETS = "{\"view\":\"datasets\",\"scope\":{\"library\":null}}";
  private static final String STUDIES_BODY =
      "{\"aggs\":{\"total_studies\":{\"cardinality\":{\"field\":\"study.studyId\"}}}}";

  /** A {@link RuleContext} whose answers each test sets. */
  private static final class FakeContext implements RuleContext {
    final Set<Integer> granted = new HashSet<>();
    final Set<Integer> owned = new HashSet<>();
    final Set<Integer> onlyAsWords = new HashSet<>();
    final Set<Integer> partly = new HashSet<>();
    final Map<Integer, Set<Integer>> studies = new HashMap<>();
    boolean hidden;
    long custodianOnlyTotal;
    final List<JsonNode> grantRequests = new java.util.ArrayList<>();

    @Override
    public Set<Integer> nonPublicStudiesWithGrant(SearchCaller c, Collection<Integer> datasetIds) {
      throw new AssertionError("The grant check must read the typed request");
    }

    @Override
    public Set<Integer> nonPublicStudiesWithGrant(
        SearchCaller c, JsonNode typed, Collection<Integer> datasetIds) {
      grantRequests.add(typed);
      return datasetIds.stream().filter(granted::contains).collect(Collectors.toSet());
    }

    @Override
    public Set<Integer> datasetsOfCustodianOrCreator(
        SearchCaller c, Collection<Integer> datasetIds) {
      return datasetIds.stream().filter(owned::contains).collect(Collectors.toSet());
    }

    @Override
    public boolean isNonPublicWithoutGrant(
        SearchCaller c, String view, String projection, JsonNode scope) {
      return hidden;
    }

    @Override
    public Set<Integer> datasetsMatchingOnlyAsWords(
        String key, List<String> values, Collection<Integer> datasetIds) {
      return datasetIds.stream().filter(onlyAsWords::contains).collect(Collectors.toSet());
    }

    @Override
    public Set<Integer> datasetsMatchingAssetValuePartly(
        JsonNode filter, Collection<Integer> datasetIds) {
      return datasetIds.stream().filter(partly::contains).collect(Collectors.toSet());
    }

    @Override
    public long submissionTotalOnlyAsCustodian(SearchCaller c) {
      return custodianOnlyTotal;
    }

    @Override
    public Map<Integer, Set<Integer>> publishedDatasetsOfStudies(Collection<Integer> studyIds) {
      Map<Integer, Set<Integer>> result = new HashMap<>();
      studyIds.forEach(s -> result.put(s, studies.getOrDefault(s, Set.of())));
      return result;
    }
  }

  private final FakeContext ctx = new FakeContext();

  private static JsonNode json(String s) {
    try {
      return MAPPER.readTree(s);
    } catch (Exception e) {
      throw new IllegalArgumentException(e);
    }
  }

  /** A bound pair that compares the fields and has one {@code changes} entry for each rule. */
  private static Bound pair(List<String> compare, List<String> rules, String typed, String body) {
    String changes =
        rules.stream()
            .map(
                r -> {
                  // A rule is proposed unless it is written as "rule=decided".
                  String[] parts = r.split("=");
                  String status = parts.length > 1 ? parts[1] : "proposed";
                  return "{\"source\":\"s\",\"expect\":\"e\",\"status\":\"%s\",\"rule\":\"%s\"}"
                      .formatted(status, parts[0]);
                })
            .collect(Collectors.joining(","));
    String fields = compare.stream().map(f -> "\"" + f + "\"").collect(Collectors.joining(","));
    JsonNode node =
        json(
            "{\"id\":\"p\",\"typed\":%s,\"compare\":[%s],\"changes\":[%s]}"
                .formatted(typed, fields, changes));
    JsonNode request = json("{\"endpoint\":\"v2\",\"body\":" + body + "}");
    return new Bound(new Pair("f.json", "p", request, node), json(body), json(typed), json("{}"));
  }

  private static Bound pair(List<String> compare, List<String> rules) {
    return pair(compare, rules, DATASETS, "{}");
  }

  private static SideResult rows(List<String> ids, Long total) {
    return new SideResult(ids, total, Map.of(), Map.of(), false);
  }

  /** An ES side that stopped at its hit cap: its total has {@code relation: gte}. */
  private static SideResult cappedRows(List<String> ids, Long total) {
    return new SideResult(ids, total, Map.of(), Map.of(), false, true);
  }

  private static SideResult facets(Map<String, Map<String, Long>> facets) {
    return new SideResult(List.of("1"), 1L, facets, Map.of(), false);
  }

  private PairResult compare(Bound pair, SideResult es, SideResult typed) {
    return ParityComparison.compare(pair, CALLER, es, typed, ctx);
  }

  @Test
  void sameWhenAllComparedFieldsAgree() {
    Map<String, Map<String, Long>> buckets = Map.of("dac", Map.of("Broad DAC", 2L));
    String typed = "{\"view\":\"datasets\",\"facets\":[{\"key\":\"dac\"}]}";
    SideResult side = new SideResult(List.of("1", "2"), 2L, buckets, Map.of(), false);

    PairResult result =
        compare(
            pair(List.of("ids", "order", "total", "facets"), List.of(), typed, "{}"), side, side);

    assertEquals(new PairResult("p", PairStatus.SAME, null, List.of(), List.of(), null), result);
  }

  @Test
  void differentIdsListOnlyEsAndOnlyTyped() {
    PairResult result =
        compare(
            pair(List.of("ids"), List.of()),
            rows(List.of("1", "2", "3"), 3L),
            rows(List.of("2", "3", "4"), 3L));

    assertEquals(PairStatus.DIFFERENT, result.status());
    assertEquals(
        List.of(new Difference("ids", List.of("1"), List.of("4"), null, null, null)),
        result.differences());
  }

  @Test
  void orderDifferenceOnlyWhenOrderIsCompared() {
    SideResult es = rows(List.of("1", "2"), 2L);
    SideResult typed = rows(List.of("2", "1"), 2L);

    assertEquals(PairStatus.SAME, compare(pair(List.of("ids"), List.of()), es, typed).status());
    PairResult ordered = compare(pair(List.of("ids", "order"), List.of()), es, typed);
    assertEquals(PairStatus.DIFFERENT, ordered.status());
    assertEquals(
        List.of(new Difference("order", List.of(), List.of(), null, null, null)),
        ordered.differences());
  }

  @Test
  void orderComparesOnlyTheSharedIds() {
    ctx.granted.add(2);

    PairResult result =
        compare(
            pair(List.of("ids", "order"), List.of("non-public-grant")),
            rows(List.of("1", "3"), 2L),
            rows(List.of("1", "2", "3"), 3L));

    assertEquals(List.of("ids"), result.differences().stream().map(Difference::field).toList());
    assertEquals(PairStatus.EXPECTED_CHANGE, result.status());
  }

  @Test
  void extraNonPublicIdsAreExpectedWithTheRule() {
    ctx.granted.add(2);

    PairResult result =
        compare(
            pair(List.of("ids", "total"), List.of("non-public-grant")),
            rows(List.of("1"), 1L),
            rows(List.of("1", "2"), 2L));

    assertEquals(PairStatus.EXPECTED_CHANGE, result.status());
    assertEquals(List.of("non-public-grant"), result.rules());
    assertEquals(
        List.of(
            new Difference("ids", List.of(), List.of("2"), null, null, null),
            new Difference("total", List.of(), List.of(), 1L, 2L, null)),
        result.differences());
  }

  @Test
  void extraIdsWithoutAGrantStayDifferent() {
    PairResult result =
        compare(
            pair(List.of("ids"), List.of("non-public-grant")),
            rows(List.of("1"), 1L),
            rows(List.of("1", "2"), 2L));

    assertEquals(PairStatus.DIFFERENT, result.status());
  }

  @Test
  void aTotalOfAPartialPageIsNotExplainedByAGrant() {
    ctx.granted.add(2);

    PairResult result =
        compare(
            pair(List.of("ids", "total"), List.of("non-public-grant")),
            rows(List.of("1"), 30L),
            rows(List.of("1", "2"), 31L));

    assertEquals(PairStatus.DIFFERENT, result.status());
  }

  @Test
  void custodianOwnerExplainsExtraTypedIds() {
    ctx.owned.add(2);

    PairResult result =
        compare(
            pair(List.of("ids"), List.of("custodian-owner")),
            rows(List.of("1"), 1L),
            rows(List.of("1", "2"), 2L));

    assertEquals(PairStatus.EXPECTED_CHANGE, result.status());
    assertEquals(List.of("custodian-owner"), result.rules());
  }

  @Test
  void eachIdNeedsARule() {
    String typed =
        "{\"view\":\"datasets\",\"filters\":[{\"key\":\"dataType\",\"values\":[\"WGS\"]}]}";
    Bound both =
        pair(List.of("ids"), List.of("non-public-grant", "whole-value-filter"), typed, "{}");
    ctx.granted.add(4);
    ctx.onlyAsWords.add(1);

    PairResult result =
        compare(both, rows(List.of("1", "2", "3"), 3L), rows(List.of("2", "3", "4"), 3L));
    assertEquals(PairStatus.EXPECTED_CHANGE, result.status());
    assertEquals(List.of("non-public-grant", "whole-value-filter"), result.rules());

    ctx.onlyAsWords.clear();
    assertEquals(
        PairStatus.DIFFERENT,
        compare(both, rows(List.of("1", "2", "3"), 3L), rows(List.of("2", "3", "4"), 3L)).status());
  }

  @Test
  void partialAssetFilterExplainsExtraTypedIds() {
    String typed =
        "{\"view\":\"datasets\",\"filters\":[{\"key\":\"modelLicense\",\"values\":[\"mit\"]}]}";
    ctx.partly.add(2);

    PairResult result =
        compare(
            pair(List.of("ids"), List.of("partial-asset-filter"), typed, "{}"),
            rows(List.of("1"), 1L),
            rows(List.of("1", "2"), 2L));

    assertEquals(PairStatus.EXPECTED_CHANGE, result.status());
  }

  @Test
  void aStudyIdIsExplainedByItsDatasets() {
    String typed = "{\"view\":\"studies\"}";
    ctx.studies.put(20, Set.of(200, 201));
    ctx.granted.add(201);

    PairResult result =
        compare(
            pair(List.of("ids"), List.of("non-public-grant"), typed, STUDIES_BODY),
            rows(List.of("10"), 1L),
            rows(List.of("10", "20"), 2L));

    assertEquals(PairStatus.EXPECTED_CHANGE, result.status());
    // The grants depend on the view, so the check gets the typed request of the pair.
    assertEquals("studies", ctx.grantRequests.getFirst().path("view").asText());
  }

  @Test
  void hitCapExplainsTotal10000VersusMore() {
    PairResult result =
        compare(
            pair(List.of("total"), List.of("es-hit-cap")),
            cappedRows(List.of("1"), 10_000L),
            rows(List.of("1"), 12_000L));

    assertEquals(PairStatus.EXPECTED_CHANGE, result.status());
    assertEquals(List.of("es-hit-cap"), result.rules());
  }

  @Test
  void hitCapDoesNotExplainAnExactTotalOf10000() {
    PairResult result =
        compare(
            pair(List.of("total"), List.of("es-hit-cap")),
            rows(List.of("1"), 10_000L),
            rows(List.of("1"), 10_001L));

    assertEquals(PairStatus.DIFFERENT, result.status());
  }

  @Test
  void hitCapDoesNotExplainTotal9000Versus9001() {
    PairResult result =
        compare(
            pair(List.of("total"), List.of("es-hit-cap")),
            rows(List.of("1"), 9_000L),
            rows(List.of("1"), 9_001L));

    assertEquals(PairStatus.DIFFERENT, result.status());
  }

  @Test
  void cardinalityMustBeEqualBelowThreshold() {
    Bound studies =
        pair(List.of("total"), List.of("es-cardinality"), "{\"view\":\"studies\"}", STUDIES_BODY);

    assertEquals(
        PairStatus.DIFFERENT,
        compare(studies, rows(List.of("1"), 2_999L), rows(List.of("1"), 3_000L)).status());
    assertEquals(
        PairStatus.EXPECTED_CHANGE,
        compare(studies, rows(List.of("1"), 9_400L), rows(List.of("1"), 10_000L)).status());
    assertEquals(
        PairStatus.DIFFERENT,
        compare(studies, rows(List.of("1"), 9_399L), rows(List.of("1"), 10_000L)).status());
  }

  @Test
  void cardinalityNeedsACardinalityAggregation() {
    Bound noCardinality =
        pair(List.of("total"), List.of("es-cardinality"), "{\"view\":\"studies\"}", "{}");

    assertEquals(
        PairStatus.DIFFERENT,
        compare(noCardinality, rows(List.of("1"), 9_500L), rows(List.of("1"), 10_000L)).status());
  }

  @Test
  void cardinalityExplainsAStudyCount() {
    Bound dashboard =
        pair(List.of("counts"), List.of("es-cardinality"), "{\"method\":\"m\"}", STUDIES_BODY);
    SideResult es =
        new SideResult(List.of(), null, Map.of(), Map.of("dataLibrary.studies", 9_500L), false);
    SideResult typed =
        new SideResult(List.of(), null, Map.of(), Map.of("dataLibrary.studies", 10_000L), false);
    SideResult typedDatasets =
        new SideResult(List.of(), null, Map.of(), Map.of("dataLibrary.datasets", 10_000L), false);
    SideResult esDatasets =
        new SideResult(List.of(), null, Map.of(), Map.of("dataLibrary.datasets", 9_500L), false);

    assertEquals(PairStatus.EXPECTED_CHANGE, compare(dashboard, es, typed).status());
    assertEquals(
        List.of(
            new Difference("counts", List.of(), List.of(), 9_500L, 10_000L, "dataLibrary.studies")),
        compare(dashboard, es, typed).differences());
    assertEquals(PairStatus.DIFFERENT, compare(dashboard, esDatasets, typedDatasets).status());
  }

  @Test
  void bucketCapExplainsExtraTypedStudies() {
    List<String> tenThousand = new java.util.ArrayList<>();
    for (int i = 1; i <= 10_000; i++) {
      tenThousand.add(String.valueOf(i));
    }
    List<String> more = new java.util.ArrayList<>(tenThousand);
    more.add("10001");
    Bound studies =
        pair(List.of("ids"), List.of("es-bucket-cap"), "{\"view\":\"studies\"}", STUDIES_BODY);

    assertEquals(
        PairStatus.EXPECTED_CHANGE,
        compare(studies, rows(tenThousand, 10_000L), rows(more, 10_001L)).status());
    assertEquals(
        PairStatus.DIFFERENT,
        compare(studies, rows(tenThousand.subList(0, 9_999), 9_999L), rows(more, 10_001L))
            .status());
    // ES stops at exactly 10,000 buckets, so a side with more did not stop at the cap.
    List<String> moreStill = new java.util.ArrayList<>(more);
    moreStill.add("10002");
    assertEquals(
        PairStatus.DIFFERENT,
        compare(studies, rows(more, 10_001L), rows(moreStill, 10_002L)).status());
  }

  @Test
  void bucketCapExplainsNoCount() {
    Bound counts = pair(List.of("totals"), List.of("es-bucket-cap"), "{\"view\":\"counts\"}", "{}");
    Map<String, Long> buckets = new HashMap<>();
    for (int i = 1; i <= 10_000; i++) {
      buckets.put(String.valueOf(i), 1L);
    }
    SideResult es =
        new SideResult(List.of(), null, Map.of("studies", buckets), Map.of("models", 5L), false);
    SideResult typed = new SideResult(List.of(), null, Map.of(), Map.of("models", 9L), false);

    assertEquals(PairStatus.DIFFERENT, compare(counts, es, typed).status());
  }

  @Test
  void facetDifferencesShowHashedValuesOutsideTheAllowList() {
    String typed = "{\"view\":\"datasets\",\"facets\":[{\"key\":\"dac\"},{\"key\":\"dataUse\"}]}";
    Map<String, Map<String, Long>> es = new LinkedHashMap<>();
    es.put("dac", Map.of("Broad DAC", 2L));
    es.put("dataUse", Map.of("GRU", 1L));
    es.put("studies", Map.of("7", 1L));
    Map<String, Map<String, Long>> ty = new LinkedHashMap<>();
    ty.put("dac", Map.of("Other DAC", 2L));
    ty.put("dataUse", Map.of("GRU", 3L));

    PairResult result =
        compare(pair(List.of("facets"), List.of(), typed, "{}"), facets(es), facets(ty));

    assertEquals(
        List.of(
            new Difference(
                "facets",
                List.of(ReportValues.facetValue("dac", "Broad DAC")),
                List.of(ReportValues.facetValue("dac", "Other DAC")),
                null,
                null,
                "dac"),
            new Difference("facets", List.of(), List.of(), 1L, 3L, "dataUse/GRU")),
        result.differences());
  }

  @Test
  void anOptionPairComparesOnlyTheValues() {
    String typed = "{\"view\":\"assets\",\"facets\":[{\"key\":\"dataUse\"}]}";
    Bound options = pair(List.of("facets"), List.of(), typed, "{}");
    ((com.fasterxml.jackson.databind.node.ObjectNode) options.pair().node())
        .putObject("browser")
        .put("options", true);

    PairResult result =
        compare(
            options,
            facets(Map.of("dataUse", Map.of("GRU", 1L))),
            facets(Map.of("dataUse", Map.of("GRU", 4L))));

    assertEquals(PairStatus.SAME, result.status());
  }

  @Test
  void refusedWithRuleIsRefused() {
    ctx.hidden = true;

    PairResult result =
        compare(
            pair(List.of("ids"), List.of("refused-404")),
            rows(List.of("1"), 1L),
            SideResult.ofRefused());

    assertEquals(PairStatus.REFUSED, result.status());
    assertEquals(List.of("refused-404"), result.rules());
  }

  @Test
  void refusedWithRuleButAGrantIsDifferent() {
    PairResult result =
        compare(
            pair(List.of("ids"), List.of("refused-404")),
            rows(List.of("1"), 1L),
            SideResult.ofRefused());

    assertEquals(PairStatus.DIFFERENT, result.status());
  }

  @Test
  void refusedWithoutRuleIsDifferent() {
    ctx.hidden = true;

    PairResult result =
        compare(pair(List.of("ids"), List.of()), rows(List.of("1"), 1L), SideResult.ofRefused());

    assertEquals(PairStatus.DIFFERENT, result.status());
    assertEquals(
        List.of(new Difference("refused", List.of(), List.of(), null, null, null)),
        result.differences());
  }

  @Test
  void refusedIsNotEmptyWhenEsHasNoRows() {
    PairResult result =
        compare(pair(List.of("ids"), List.of()), rows(List.of(), 0L), SideResult.ofRefused());

    assertEquals(PairStatus.DIFFERENT, result.status());
  }

  @Test
  void bothEmptyIsEmpty() {
    PairResult result =
        compare(pair(List.of("ids", "total"), List.of()), rows(List.of(), 0L), rows(List.of(), 0L));

    assertEquals(new PairResult("p", PairStatus.EMPTY, null, List.of(), List.of(), null), result);
  }

  @Test
  void unbuiltRuleExplainsNothing() {
    // Each check of the fake context would explain both ids, if a built rule asked it.
    ctx.granted.addAll(Set.of(1, 2));
    ctx.owned.addAll(Set.of(1, 2));
    ctx.onlyAsWords.addAll(Set.of(1, 2));
    ctx.partly.addAll(Set.of(1, 2));
    String typed =
        "{\"view\":\"datasets\",\"filters\":[{\"key\":\"dataType\",\"values\":[\"WGS\"]}]}";

    PairResult result =
        compare(
            pair(List.of("ids"), List.of("case-sort", "facet-value-cap"), typed, "{}"),
            rows(List.of("1"), 1L),
            rows(List.of("2"), 1L));

    assertEquals(PairStatus.DIFFERENT, result.status());
    assertEquals(List.of(), result.rules());
    assertEquals(null, result.changeStatus());
  }

  @Test
  void anExpectedChangeIsProposedWhenAnExplainingEntryIsProposed() {
    ctx.granted.add(2);
    SideResult es = rows(List.of("1"), 1L);
    SideResult typed = rows(List.of("1", "2"), 2L);

    PairResult decided =
        compare(pair(List.of("ids"), List.of("non-public-grant=decided", "es-hit-cap")), es, typed);
    PairResult proposed =
        compare(
            pair(List.of("ids"), List.of("non-public-grant=decided", "non-public-grant")),
            es,
            typed);

    assertEquals(PairStatus.EXPECTED_CHANGE, decided.status());
    // The proposed es-hit-cap entry explained nothing, so its status does not count.
    assertEquals("decided", decided.changeStatus());
    assertEquals("proposed", proposed.changeStatus());
  }

  @Test
  void aRefusalTakesTheStatusOfItsEntry() {
    ctx.hidden = true;
    SideResult es = rows(List.of("1"), 1L);

    assertEquals(
        "decided",
        compare(pair(List.of("ids"), List.of("refused-404=decided")), es, SideResult.ofRefused())
            .changeStatus());
    assertEquals(
        "proposed",
        compare(pair(List.of("ids"), List.of("refused-404")), es, SideResult.ofRefused())
            .changeStatus());
  }

  @Test
  void aDifferentPairHasNoChangeStatus() {
    PairResult result =
        compare(
            pair(List.of("ids"), List.of("non-public-grant")),
            rows(List.of("1"), 1L),
            rows(List.of("1", "2"), 2L));

    assertEquals(PairStatus.DIFFERENT, result.status());
    assertEquals(null, result.changeStatus());
  }

  @Test
  void statusIsWrittenInKebabCase() {
    assertEquals("expected-change", PairStatus.EXPECTED_CHANGE.value());
    assertEquals("not-available", PairStatus.NOT_AVAILABLE.value());
  }

  private static final String DAC_FACET = "{\"view\":\"datasets\",\"facets\":[{\"key\":\"dac\"}]}";

  private static SideResult rowsWithFacets(List<String> ids, Map<String, Long> dacBuckets) {
    return new SideResult(ids, (long) ids.size(), Map.of("dac", dacBuckets), Map.of(), false);
  }

  private static final String DATA_USE_FACET =
      "{\"view\":\"datasets\",\"facets\":[{\"key\":\"dataUse\"}]}";

  private static SideResult rowsWithFacets(
      List<String> ids, String key, Map<String, Long> buckets) {
    return new SideResult(ids, (long) ids.size(), Map.of(key, buckets), Map.of(), false);
  }

  @Test
  void facetCountsOfTheExtraRowsAreExplainedByTheRuleOfTheRows() {
    ctx.owned.add(2);

    // dataUse is a list key: the one extra row can hold both codes.
    PairResult result =
        compare(
            pair(
                List.of("ids", "total", "facets"),
                List.of("custodian-owner"),
                DATA_USE_FACET,
                "{}"),
            rowsWithFacets(List.of("1"), "dataUse", Map.of("A", 1L)),
            rowsWithFacets(List.of("1", "2"), "dataUse", Map.of("A", 2L, "B", 1L)));

    assertEquals(PairStatus.EXPECTED_CHANGE, result.status());
    assertEquals(List.of("custodian-owner"), result.rules());
    assertEquals(
        List.of("ids", "total", "facets", "facets"),
        result.differences().stream().map(Difference::field).toList());
  }

  @Test
  void aSingleValuedFacetKeyCountsEachExtraRowInOneBucket() {
    ctx.owned.add(2);
    Bound owner =
        pair(List.of("ids", "total", "facets"), List.of("custodian-owner"), DAC_FACET, "{}");

    // One extra row adds one to one bucket of dac.
    assertEquals(
        PairStatus.EXPECTED_CHANGE,
        compare(
                owner,
                rowsWithFacets(List.of("1"), Map.of("A", 1L)),
                rowsWithFacets(List.of("1", "2"), Map.of("A", 1L, "B", 1L)))
            .status());
    // One extra row cannot add one to two buckets of dac.
    PairResult twoBuckets =
        compare(
            owner,
            rowsWithFacets(List.of("1"), Map.of("A", 1L)),
            rowsWithFacets(List.of("1", "2"), Map.of("A", 2L, "B", 1L)));
    assertEquals(PairStatus.DIFFERENT, twoBuckets.status());
    assertEquals(null, twoBuckets.changeStatus());
    // A bucket with less on the typed side, offset by another, is not explained either.
    assertEquals(
        PairStatus.DIFFERENT,
        compare(
                owner,
                rowsWithFacets(List.of("1"), Map.of("A", 1L, "C", 1L)),
                rowsWithFacets(List.of("1", "2"), Map.of("A", 2L, "B", 1L)))
            .status());
  }

  @Test
  void aFacetCountAboveTheExtraRowsOrLowerOnTheTypedSideStaysDifferent() {
    ctx.granted.add(2);
    Bound grant =
        pair(List.of("ids", "total", "facets"), List.of("non-public-grant"), DAC_FACET, "{}");

    // ES has more in a bucket.
    assertEquals(
        PairStatus.DIFFERENT,
        compare(
                grant,
                rowsWithFacets(List.of("1"), Map.of("A", 1L, "B", 2L)),
                rowsWithFacets(List.of("1", "2"), Map.of("A", 2L, "B", 1L)))
            .status());
    // One extra row cannot add two to a bucket.
    assertEquals(
        PairStatus.DIFFERENT,
        compare(
                grant,
                rowsWithFacets(List.of("1"), Map.of("A", 1L)),
                rowsWithFacets(List.of("1", "2"), Map.of("A", 3L)))
            .status());
    // A rule that does not hold for the extra row explains no bucket.
    ctx.granted.clear();
    assertEquals(
        PairStatus.DIFFERENT,
        compare(
                grant,
                rowsWithFacets(List.of("1"), Map.of("A", 1L)),
                rowsWithFacets(List.of("1", "2"), Map.of("A", 2L)))
            .status());
  }

  private static SideResult submissionCount(long count) {
    return new SideResult(List.of(), null, Map.of(), Map.of("count", count), false);
  }

  private static Bound submissions(String rule) {
    return pair(List.of("counts"), List.of(rule), "{\"method\":\"getDataSubmissionCount\"}", "{}");
  }

  @Test
  void aSubmissionCountAboveByTheCustodianRowsIsExplained() {
    ctx.custodianOnlyTotal = 2;

    PairResult result =
        compare(submissions("custodian-owner"), submissionCount(6), submissionCount(8));

    assertEquals(PairStatus.EXPECTED_CHANGE, result.status());
    assertEquals(List.of("custodian-owner"), result.rules());
  }

  @Test
  void aSubmissionCountOffByOneOrUnderAnotherRuleStaysDifferent() {
    ctx.custodianOnlyTotal = 1;

    assertEquals(
        PairStatus.DIFFERENT,
        compare(submissions("custodian-owner"), submissionCount(6), submissionCount(8)).status());
    ctx.custodianOnlyTotal = 2;
    assertEquals(
        PairStatus.DIFFERENT,
        compare(submissions("non-public-grant"), submissionCount(6), submissionCount(8)).status());
  }
}
