package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class TypedSearchTypesTest {

  static Stream<Arguments> scopes() {
    return Stream.of(
        Arguments.of(new SearchScope.Library("broad"), "library"),
        Arguments.of(new SearchScope.OwnedByMe(), "ownedByMe"),
        Arguments.of(new SearchScope.Dacs(List.of(1)), "dacIds"),
        Arguments.of(new SearchScope.Study(1), "studyId"),
        Arguments.of(new SearchScope.Datasets(List.of(1)), "datasetIds"),
        Arguments.of(new SearchScope.DatasetIdentifiers(List.of("DUOS-1")), "datasetIdentifiers"));
  }

  @ParameterizedTest
  @MethodSource("scopes")
  void eachScopeHasTheNameOfTheContract(SearchScope scope, String name) {
    assertEquals(name, scope.scopeName());
  }

  @Test
  void theListsOfAScopeCannotChange() {
    List<Integer> ids = new ArrayList<>(List.of(1));
    List<String> identifiers = new ArrayList<>(List.of("DUOS-1"));
    SearchScope.Dacs dacs = new SearchScope.Dacs(ids);
    SearchScope.Datasets datasets = new SearchScope.Datasets(ids);
    SearchScope.DatasetIdentifiers named = new SearchScope.DatasetIdentifiers(identifiers);
    ids.add(2);
    identifiers.add("DUOS-2");

    assertEquals(List.of(1), dacs.dacIds());
    assertEquals(List.of(1), datasets.datasetIds());
    assertEquals(List.of("DUOS-1"), named.identifiers());
    List<Integer> dacIds = dacs.dacIds();
    assertThrows(UnsupportedOperationException.class, () -> dacIds.add(3));
  }

  @Test
  void theValuesOfAFilterCannotChange() {
    List<String> text = new ArrayList<>(List.of("a"));
    List<Boolean> flags = new ArrayList<>(List.of(true));
    SearchFilter.Text textFilter = new SearchFilter.Text(DatasetSearchKey.DATASET_NAME, text);
    SearchFilter.Flags flagFilter = new SearchFilter.Flags(DatasetSearchKey.DATASET_NAME, flags);
    text.add("b");
    flags.add(false);

    assertEquals(List.of("a"), textFilter.values());
    assertEquals(List.of(true), flagFilter.values());
  }

  @Test
  void aRangeKeepsItsBounds() {
    SearchFilter.NumberRange numbers =
        new SearchFilter.NumberRange(DatasetSearchKey.DATASET_NAME, BigDecimal.ONE, null);
    SearchFilter.DateRange dates =
        new SearchFilter.DateRange(DatasetSearchKey.DATASET_NAME, null, LocalDate.of(2026, 1, 1));

    assertEquals(BigDecimal.ONE, numbers.gte());
    assertEquals(LocalDate.of(2026, 1, 1), dates.lte());
  }

  @Test
  void theListsOfARequestCannotChange() {
    List<SearchFilter> filters = new ArrayList<>();
    List<TypedSearchRequest.Facet> facets = new ArrayList<>();
    TypedSearchRequest request =
        new TypedSearchRequest(
            SearchView.DATASETS,
            null,
            new SearchScope.OwnedByMe(),
            null,
            filters,
            facets,
            new TypedSearchRequest.Sort(DatasetSearchKey.DATASET_NAME, true),
            new TypedSearchRequest.Page(0, TypedSearchRequest.DEFAULT_PAGE_LIMIT),
            null);
    filters.add(new SearchFilter.Text(DatasetSearchKey.DATASET_NAME, List.of("a")));
    facets.add(new TypedSearchRequest.Facet(DatasetSearchKey.DATASET_NAME, 10));

    assertEquals(List.of(), request.filters());
    assertEquals(List.of(), request.facets());
    assertEquals("datasets", TypedSearchRequest.viewName(request.view()));
  }

  @Test
  void aResponseKeepsItsParts() {
    TypedSearchResponse.Rows rows =
        new TypedSearchResponse.Rows(
            "datasets",
            1,
            new TypedSearchRequest.Page(0, 25),
            List.of(Map.of("datasetName", "a")),
            Map.of("dac", List.of(new TypedSearchResponse.FacetBucket("A", 1))));
    TypedSearchResponse.Counts counts =
        new TypedSearchResponse.Counts("counts", Map.of("datasets", 1L));

    assertEquals(1, rows.facets().get("dac").get(0).count());
    assertEquals(1L, counts.totals().get("datasets"));
  }

  @Test
  void theDefaultLimitsAreThoseOfTheContract() {
    assertEquals(1_048_576, TypedSearchLimits.DEFAULT.maxBodyBytes());
    assertEquals(10_000, TypedSearchLimits.DEFAULT.maxPageLimit());
    assertEquals(1_000, TypedSearchLimits.DEFAULT.maxTextLength());
  }

  @Test
  void eachRefusalHasItsStatus() {
    assertEquals(400, TypedSearchException.badRequest("x").status());
    assertEquals(403, TypedSearchException.notPermitted("studyId").status());
    assertEquals(
        "Not permitted: studyId", TypedSearchException.notPermitted("studyId").getMessage());
    assertEquals(501, TypedSearchException.viewNotAvailable("studies").status());
    assertEquals(
        "View not available: studies",
        TypedSearchException.viewNotAvailable("studies").getMessage());
    assertEquals(500, TypedSearchException.failed().status());
    assertEquals("Search failed", TypedSearchException.failed().getMessage());
  }

  @Test
  void anEchoedValueIsCutAtSixtyFourCodePoints() {
    String emoji = "😀";

    assertEquals(emoji.repeat(64), TypedSearchException.echoed(emoji.repeat(64)));
    assertEquals(emoji.repeat(64) + "…", TypedSearchException.echoed(emoji.repeat(65)));
  }
}
