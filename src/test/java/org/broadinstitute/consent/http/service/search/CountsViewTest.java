package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchOperation.FACET;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FILTER;
import static org.broadinstitute.consent.http.service.search.SearchOperation.SORT;
import static org.broadinstitute.consent.http.service.search.SearchView.COUNTS;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.DacLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Dacs;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Datasets;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.FullLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Library;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Scope;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Study;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** docs/plans/typed-search-counts.md, sections 1 and 2. */
class CountsViewTest {

  static Stream<Scope> scopes() {
    return Stream.of(
        new FullLibrary(), new Library(Set.of("tag"), Set.of(), null), new OwnedByCaller());
  }

  static Stream<Arguments> refusedScopes() {
    return Stream.of(
        Arguments.of(new Study(42), "Scope not accepted by view counts: studyId"),
        Arguments.of(new Dacs(Set.of(3)), "Scope not accepted by view counts: dacIds"),
        Arguments.of(new Datasets(Set.of(10)), "Scope not accepted by view counts: datasetIds"));
  }

  @Test
  void testTotalsAreTheTenNamesOfTheDocumentInOrder() {
    assertEquals(
        List.of(
            "studies",
            "datasets",
            "models",
            "workspaces",
            "clinical_trials",
            "biospecimens",
            "publications",
            "presentations",
            "intellectual_properties",
            "funding_resources"),
        Arrays.stream(CountsTotal.values()).map(CountsTotal::totalName).toList());
  }

  /** Each total equals the total of one view, so it uses the rules of that view. */
  @Test
  void testEachTotalNamesItsView() {
    assertEquals(SearchView.STUDIES, CountsTotal.STUDIES.view());
    assertEquals(SearchView.DATASETS, CountsTotal.DATASETS.view());
    assertEquals(Optional.empty(), CountsTotal.STUDIES.assetType());
    assertEquals(Optional.empty(), CountsTotal.DATASETS.assetType());
    for (SearchAssetType assetType : SearchAssetType.values()) {
      CountsTotal total =
          Arrays.stream(CountsTotal.values())
              .filter(candidate -> candidate.assetType().equals(Optional.of(assetType)))
              .findFirst()
              .orElseThrow();

      assertEquals(SearchView.ASSETS, total.view());
      assertEquals(assetType.typeName(), total.totalName());
    }
  }

  /** The view takes each filter key of the other views, and the same key object. */
  @ParameterizedTest
  @EnumSource(AssetFilterKey.class)
  void testAssetFilterKeyIsAFilterOfTheView(AssetFilterKey key) {
    assertSame(key, SearchFieldRegistry.require(COUNTS, FILTER, key.key()));
  }

  @ParameterizedTest
  @EnumSource(DatasetSearchKey.class)
  void testDatasetFilterKeyIsAFilterOfTheView(DatasetSearchKey key) {
    if (key.operations().contains(FILTER)) {
      assertSame(key, SearchFieldRegistry.require(COUNTS, FILTER, key.key()));
    } else {
      assertDenied(FILTER, key.key());
    }
  }

  /** The response has no bucket and no order, so the view has no facet key and no sort key. */
  @Test
  void testViewHasNoFacetAndNoSort() {
    Stream<String> keys =
        Stream.of(
                Arrays.stream(DatasetSearchKey.values()).map(SearchKey::key),
                Arrays.stream(StudySortKey.values()).map(SearchKey::key),
                Arrays.stream(AssetFilterKey.values()).map(SearchKey::key),
                Arrays.stream(SearchAssetType.values())
                    .flatMap(assetType -> AssetSortKey.of(assetType).stream())
                    .map(SearchKey::key))
            .flatMap(stream -> stream);

    keys.forEach(
        key -> {
          assertDenied(FACET, key);
          assertDenied(SORT, key);
        });
  }

  @Test
  void testKeyThatIsNotAFilterKeyIsDenied() {
    for (String key : List.of("piName", "maintainerName", "donorId", "dataCustodianEmail", "x")) {
      assertDenied(FILTER, key);
    }
  }

  @ParameterizedTest
  @MethodSource("scopes")
  void testScopeOfTheViewIsAccepted(Scope scope) {
    assertDoesNotThrow(() -> CountsViewPolicy.requireScope(scope));
  }

  @ParameterizedTest
  @MethodSource("refusedScopes")
  void testScopeOfADifferentViewIsRefused(Scope scope, String message) {
    SearchFieldException e =
        assertThrows(SearchFieldException.class, () -> CountsViewPolicy.requireScope(scope));

    assertEquals(message, e.getMessage());
  }

  @Test
  void testDacLibraryScopeIsNotASearchScope() {
    Scope dashboard = new DacLibrary(Set.of(1));

    assertThrows(IllegalArgumentException.class, () -> CountsViewPolicy.requireScope(dashboard));
  }

  private static void assertDenied(SearchOperation operation, String key) {
    assertThrows(
        SearchFieldException.class, () -> SearchFieldRegistry.require(COUNTS, operation, key));
  }
}
