package org.broadinstitute.consent.http.service.search.parity;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.Bound;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog.Pair;
import org.junit.jupiter.api.Test;

class ParityComparisonTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String DATASETS = "{\"view\":\"datasets\",\"scope\":{\"library\":null}}";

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
                r ->
                    "{\"source\":\"s\",\"expect\":\"e\",\"status\":\"proposed\",\"rule\":\"%s\"}"
                        .formatted(r))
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

  private static SideResult facets(Map<String, Map<String, Long>> facets) {
    return new SideResult(List.of("1"), 1L, facets, Map.of(), false);
  }

  private static PairResult compare(Bound pair, SideResult es, SideResult typed) {
    return ParityComparison.compare(pair, es, typed);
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
    PairResult result =
        compare(
            pair(List.of("ids", "order"), List.of()),
            rows(List.of("1", "3"), 2L),
            rows(List.of("1", "2", "3"), 3L));

    assertEquals(List.of("ids"), result.differences().stream().map(Difference::field).toList());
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
  void refusedWithoutRuleIsDifferent() {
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
  void statusIsWrittenInKebabCase() {
    assertEquals("expected-change", PairStatus.EXPECTED_CHANGE.value());
    assertEquals("not-available", PairStatus.NOT_AVAILABLE.value());
  }
}
