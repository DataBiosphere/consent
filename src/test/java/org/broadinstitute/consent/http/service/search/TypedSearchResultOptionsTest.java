package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.google.gson.JsonParser;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class TypedSearchResultOptionsTest {

  private static final Function<String, SearchKey> FACET_KEYS =
      key -> SearchFieldRegistry.require(SearchView.DATASETS, SearchOperation.FACET, key);
  private static final Function<String, SearchKey> SORT_KEYS =
      key -> SearchFieldRegistry.require(SearchView.DATASETS, SearchOperation.SORT, key);
  private static final TypedSearchLimits SMALL = new TypedSearchLimits(1_000, 5, 2, 2, 3, 4, 6);

  private final TypedSearchResultOptions options =
      new TypedSearchResultOptions(TypedSearchLimits.DEFAULT);

  @Test
  void aFacetGetsTheDefaultSizeOrItsOwn() {
    assertEquals(
        List.of(
            new TypedSearchRequest.Facet(DatasetSearchKey.DAC, 10),
            new TypedSearchRequest.Facet(DatasetSearchKey.DATA_USE_MODIFIERS, 10000)),
        facets(options, "[{\"key\":\"dac\"},{\"key\":\"dataUseModifiers\",\"size\":10000}]"));
    assertEquals(List.of(), options.facets(null, FACET_KEYS, "datasets"));
  }

  @Test
  void aSortIsAscendingByDefault() {
    assertEquals(
        new TypedSearchRequest.Sort(DatasetSearchKey.DATASET_NAME, false),
        sort("{\"key\":\"datasetName\"}"));
    assertEquals(
        new TypedSearchRequest.Sort(DatasetSearchKey.DAC, false),
        sort("{\"key\":\"dac\",\"order\":\"asc\"}"));
    assertEquals(
        new TypedSearchRequest.Sort(DatasetSearchKey.DAC, true),
        sort("{\"key\":\"dac\",\"order\":\"desc\"}"));
    assertNull(TypedSearchResultOptions.sort(null, SORT_KEYS, "datasets"));
  }

  @Test
  void anOffsetPastTheRangeOfALongReadsAsTheLargestLong() {
    assertEquals(
        new TypedSearchRequest.Page(Long.MAX_VALUE, 25),
        options.page(JsonParser.parseString("{\"offset\":9223372036854775808}")));
    assertEquals(
        new TypedSearchRequest.Page(Long.MAX_VALUE, 25),
        options.page(JsonParser.parseString("{\"offset\":" + "9".repeat(40) + "}")));
  }

  @Test
  void aPageHasTheDefaultsOfTheContract() {
    assertEquals(new TypedSearchRequest.Page(0, 25), options.page(null));
    assertEquals(new TypedSearchRequest.Page(0, 25), page(options, "{}"));
    assertEquals(
        new TypedSearchRequest.Page(Long.MAX_VALUE, 0),
        page(options, "{\"offset\":9223372036854775807,\"limit\":0}"));
    assertEquals(
        new TypedSearchRequest.Page(5, 10000), page(options, "{\"offset\":5,\"limit\":10000}"));
  }

  static Stream<Arguments> badOptions() {
    TypedSearchResultOptions options = new TypedSearchResultOptions(TypedSearchLimits.DEFAULT);
    return Stream.of(
        facet(options, "{}", "Field facets must be a list"),
        facet(options, "[5]", "Each facet must be an object"),
        facet(options, "[{\"size\":5}]", "Missing facet key"),
        facet(
            options, "[{\"key\":\"datasetName\"}]", "Unknown facet key for datasets: datasetName"),
        facet(options, "[{\"key\":\"dac\"},{\"key\":\"dac\"}]", "Facet key repeated: dac"),
        facet(options, "[{\"key\":\"dac\",\"size\":0}]", "Facet size must be 1 to 10000: dac"),
        facet(options, "[{\"key\":\"dac\",\"size\":10001}]", "Facet size must be 1 to 10000: dac"),
        facet(options, "[{\"key\":\"dac\",\"size\":\"5\"}]", "Facet size must be 1 to 10000: dac"),
        facet(options, "[{\"key\":\"dac\",\"size\":2.5}]", "Facet size must be 1 to 10000: dac"),
        facet(options, "[{\"key\":\"dac\",\"top\":5}]", "Unknown field in facet dac: top"),
        sortCase("[]", "Field sort must be an object"),
        sortCase("{\"order\":\"asc\"}", "Missing sort key"),
        sortCase("{\"key\":\"dataUse\"}", "Unknown sort key for datasets: dataUse"),
        sortCase(
            "{\"key\":\"datasetName\",\"direction\":\"asc\"}", "Unknown field in sort: direction"),
        sortCase("{\"key\":\"datasetName\",\"order\":\"up\"}", "Sort order must be asc or desc"),
        sortCase("{\"key\":\"datasetName\",\"order\":\"ASC\"}", "Sort order must be asc or desc"),
        sortCase("{\"key\":\"datasetName\",\"order\":1}", "Sort order must be asc or desc"),
        pageCase(options, "5", "Field page must be an object"),
        pageCase(options, "{\"size\":10}", "Unknown field in page: size"),
        pageCase(options, "{\"offset\":-1}", "page.offset must be a whole number of 0 or more"),
        pageCase(options, "{\"offset\":1.0}", "page.offset must be a whole number of 0 or more"),
        pageCase(options, "{\"offset\":1e2}", "page.offset must be a whole number of 0 or more"),
        pageCase(options, "{\"offset\":[1]}", "page.offset must be a whole number of 0 or more"),
        pageCase(options, "{\"offset\":\"1\"}", "page.offset must be a whole number of 0 or more"),
        pageCase(options, "{\"limit\":\"10\"}", "page.limit must be a whole number of 0 or more"),
        pageCase(options, "{\"limit\":-1}", "page.limit must be a whole number of 0 or more"),
        pageCase(options, "{\"limit\":1.5}", "page.limit must be a whole number of 0 or more"),
        pageCase(options, "{\"limit\":10001}", "page.limit must be 10000 or less"));
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("badOptions")
  void anOptionThatBreaksTheContractIsABadRequest(Executable parse, String message) {
    TypedSearchException e = assertThrows(TypedSearchException.class, parse);
    assertEquals(400, e.status());
    assertEquals(message, e.getMessage());
  }

  @Test
  void aConfiguredLimitBelowADefaultCapsTheDefault() {
    TypedSearchResultOptions small =
        new TypedSearchResultOptions(new TypedSearchLimits(1_000, 5, 2, 2, 3, 4, 6));

    assertEquals(new TypedSearchRequest.Page(0, 5), small.page(null));
    assertEquals(new TypedSearchRequest.Page(3, 5), page(small, "{\"offset\":3}"));
    assertEquals(
        List.of(new TypedSearchRequest.Facet(DatasetSearchKey.DAC, 6)),
        facets(small, "[{\"key\":\"dac\"}]"));
  }

  @Test
  void theFacetAndPageLimitsComeFromTheLimits() {
    TypedSearchResultOptions small = new TypedSearchResultOptions(SMALL);

    TypedSearchException size =
        assertThrows(
            TypedSearchException.class, () -> facets(small, "[{\"key\":\"dac\",\"size\":7}]"));
    TypedSearchException limit =
        assertThrows(TypedSearchException.class, () -> page(small, "{\"limit\":6}"));

    assertEquals("Facet size must be 1 to 6: dac", size.getMessage());
    assertEquals("page.limit must be 5 or less", limit.getMessage());
  }

  private static Arguments facet(TypedSearchResultOptions options, String json, String message) {
    return arguments((Executable) () -> facets(options, json), message);
  }

  private static Arguments sortCase(String json, String message) {
    return arguments((Executable) () -> sort(json), message);
  }

  private static Arguments pageCase(TypedSearchResultOptions options, String json, String message) {
    return arguments((Executable) () -> page(options, json), message);
  }

  private static List<TypedSearchRequest.Facet> facets(
      TypedSearchResultOptions options, String json) {
    return options.facets(JsonParser.parseString(json), FACET_KEYS, "datasets");
  }

  private static TypedSearchRequest.Sort sort(String json) {
    return TypedSearchResultOptions.sort(JsonParser.parseString(json), SORT_KEYS, "datasets");
  }

  private static TypedSearchRequest.Page page(TypedSearchResultOptions options, String json) {
    return options.page(JsonParser.parseString(json));
  }
}
