package org.broadinstitute.consent.http.typedsearch;

import static java.util.stream.Collectors.joining;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Checks that {@link TypedSearchRequestCheck} rejects each rule of the contract that it claims to,
 * with the error of that rule, and accepts a request at each limit of contract section 6.
 */
class TypedSearchRequestSelfTest {

  private static final String LIBRARY = "{\"view\":\"datasets\",\"scope\":{\"library\":null},";
  private static final Set<String> RESEARCHER = Set.of("RESEARCHER");

  @Test
  void checkAcceptsAnOffsetPastTheLargestInt() throws Exception {
    assertAccepted(LIBRARY + "\"page\":{\"offset\":3000000000,\"limit\":10}}", RESEARCHER);
  }

  /**
   * Requests that each break a rule of the contract: those in {@code self-test/requests.json}, and
   * requests one past each limit of contract section 6. Each case names its roles (a Researcher
   * when it names none), the start of the error the check must report, and whether that error is a
   * 403 ({@code access}) rather than a 400.
   */
  static Stream<Arguments> requestsThatBreakTheContract() throws Exception {
    List<Arguments> cases = new ArrayList<>();
    for (JsonNode c : TypedSearchFixtures.read("self-test/requests.json")) {
      Set<String> roles = c.has("roles") ? TypedSearchFixtures.strings(c.get("roles")) : RESEARCHER;
      Set<String> chairDacIds =
          c.has("chairDacIds") ? TypedSearchFixtures.strings(c.get("chairDacIds")) : null;
      cases.add(
          Arguments.of(
              c.get("request"),
              roles,
              chairDacIds,
              c.get("error").asText(),
              c.path("access").asBoolean()));
    }
    String x = "\"" + "x".repeat(1_001) + "\"";
    cases.add(shape(datasetIds(10_001), "scope value not valid: datasetIds"));
    cases.add(shape(rangeFilters(1_025), "filters must be a list of at most 1024"));
    cases.add(shape(valueFilter(times("\"x\"", 1_025)), "more than 1024 filter values"));
    // The limit is on the whole request: two filters, each under it, that together exceed it.
    cases.add(shape(twoValueFilters(512, 513), "more than 1024 filter values"));
    cases.add(shape(LIBRARY + "\"search\":" + x + "}", "search is longer than 1000"));
    cases.add(shape(valueFilter(x), "filter dac has a value of the wrong type or length"));
    return cases.stream();
  }

  private static Arguments shape(String json, String error) throws Exception {
    return Arguments.of(TypedSearchFixtures.MAPPER.readTree(json), RESEARCHER, null, error, false);
  }

  @ParameterizedTest(name = "{3}")
  @MethodSource("requestsThatBreakTheContract")
  void checkReportsTheRuleARequestBreaks(
      JsonNode request, Set<String> roles, Set<String> chairDacIds, String error, boolean access)
      throws Exception {
    List<String> shape = new ArrayList<>();
    List<String> forbidden = new ArrayList<>();
    TypedSearchRequestCheck.checkRequest(request, roles, chairDacIds, shape, forbidden);
    List<String> reported = access ? forbidden : shape;
    List<String> other = access ? shape : forbidden;
    String text = request.toString();
    String where = text.substring(0, Math.min(200, text.length())) + " -> " + shape + forbidden;
    // Each case breaks one rule, so the check reports exactly that error and nothing else.
    assertEquals(1, reported.size(), where);
    assertTrue(reported.get(0).startsWith(error), where);
    assertEquals(List.of(), other, where);
  }

  /** A request exactly at each limit of contract section 6 passes, so no limit is off by one. */
  static Stream<String> requestsAtEachLimit() {
    String x = "\"" + "x".repeat(1_000) + "\"";
    return Stream.of(
        datasetIds(10_000),
        rangeFilters(1_024),
        valueFilter(times("\"x\"", 1_024)),
        twoValueFilters(512, 512),
        LIBRARY + "\"search\":" + x + "}",
        valueFilter(x),
        LIBRARY + "\"facets\":[{\"key\":\"dac\",\"size\":10000}]}",
        LIBRARY + "\"page\":{\"offset\":0,\"limit\":10000}}",
        LIBRARY + "\"page\":{\"limit\":0}}");
  }

  @ParameterizedTest
  @MethodSource("requestsAtEachLimit")
  void checkAcceptsARequestAtEachLimit(String json) throws Exception {
    assertAccepted(json, RESEARCHER);
  }

  /** The roles that the registry names may use the scope and the projection. */
  @Test
  void checkAcceptsTheRolesOfEachScopeAndProjection() throws Exception {
    assertAccepted(
        "{\"view\":\"datasets\",\"scope\":{\"ownedByMe\":true}}", Set.of("DATASUBMITTER"));
    assertAccepted(
        "{\"view\":\"datasets\",\"scope\":{\"dacIds\":[1]},\"projection\":\"dacTable\"}",
        Set.of("CHAIRPERSON"));
  }

  /** An Admin may use dacTable for any DAC, including one they do not chair. */
  @Test
  void checkLetsAnAdminUseDacTableForAnUnchairedDac() throws Exception {
    List<String> shape = new ArrayList<>();
    List<String> access = new ArrayList<>();
    TypedSearchRequestCheck.checkRequest(
        TypedSearchFixtures.MAPPER.readTree(
            "{\"view\":\"datasets\",\"scope\":{\"dacIds\":[2]},\"projection\":\"dacTable\"}"),
        Set.of("ADMIN"),
        Set.of("1"),
        shape,
        access);
    assertEquals(List.of(), shape);
    assertEquals(List.of(), access);
  }

  private static void assertAccepted(String json, Set<String> roles) throws Exception {
    List<String> shape = new ArrayList<>();
    List<String> access = new ArrayList<>();
    TypedSearchRequestCheck.checkRequest(
        TypedSearchFixtures.MAPPER.readTree(json), roles, shape, access);
    assertEquals(List.of(), shape, json.substring(0, Math.min(200, json.length())));
    assertEquals(List.of(), access, json.substring(0, Math.min(200, json.length())));
  }

  private static String datasetIds(int count) {
    String ids = IntStream.rangeClosed(1, count).mapToObj(String::valueOf).collect(joining(","));
    return "{\"view\":\"datasets\",\"scope\":{\"datasetIds\":[" + ids + "]}}";
  }

  private static String rangeFilters(int count) {
    return LIBRARY
        + "\"filters\":["
        + times("{\"key\":\"participantCount\",\"gte\":1}", count)
        + "]}";
  }

  private static String valueFilter(String values) {
    return LIBRARY + "\"filters\":[{\"key\":\"dac\",\"values\":[" + values + "]}]}";
  }

  /** Two value filters, on dac and dataType, with the given numbers of values. */
  private static String twoValueFilters(int dac, int dataType) {
    return LIBRARY
        + "\"filters\":[{\"key\":\"dac\",\"values\":["
        + times("\"x\"", dac)
        + "]},{\"key\":\"dataType\",\"values\":["
        + times("\"x\"", dataType)
        + "]}]}";
  }

  private static String times(String json, int count) {
    return String.join(",", Collections.nCopies(count, json));
  }
}
