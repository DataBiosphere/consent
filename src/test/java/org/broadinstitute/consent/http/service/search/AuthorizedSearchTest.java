package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

class AuthorizedSearchTest {

  private static final String DATA_USE = DatasetProjection.DATA_USE.projectionName();

  private static SearchCaller caller(Integer institutionId) {
    return new SearchCaller(
        5, "caller@example.org", Set.of(UserRoles.RESEARCHER), Set.of(), Set.of(), institutionId);
  }

  private static TypedSearchRequest request(SearchView view, SearchScope scope, String projection) {
    return new TypedSearchRequest(
        view, null, scope, null, List.of(), List.of(), null, null, projection);
  }

  private static AuthorizedSearch search(
      SearchView view,
      SearchScope scope,
      String projection,
      Integer institutionId,
      Set<Integer> datasetIds) {
    return new AuthorizedSearch(
        request(view, scope, projection), caller(institutionId), datasetIds);
  }

  static Stream<Arguments> scopeRules() {
    Set<Integer> none = Set.of();
    Set<Integer> ids = Set.of(101);
    return Stream.of(
        arguments(
            new SearchScope.Library(null),
            SearchView.DATASETS,
            "library",
            null,
            none,
            new VisibleDatasetRules(
                true, false, false, true, new VisibleDatasetRules.FullLibrary())),
        arguments(
            new SearchScope.Library(null),
            SearchView.STUDIES,
            "library",
            null,
            none,
            new VisibleDatasetRules(
                true, false, false, false, new VisibleDatasetRules.FullLibrary())),
        arguments(
            new SearchScope.Library(null),
            SearchView.ASSETS,
            "row",
            null,
            none,
            new VisibleDatasetRules(
                true, false, false, false, new VisibleDatasetRules.FullLibrary())),
        arguments(
            new SearchScope.Library(SearchLibraries.MY_INSTITUTION),
            SearchView.DATASETS,
            "library",
            9,
            none,
            new VisibleDatasetRules(
                true, false, false, true, new VisibleDatasetRules.Library(Set.of(), Set.of(), 9))),
        arguments(
            new SearchScope.Library(SearchLibraries.MY_INSTITUTION),
            SearchView.DATASETS,
            "library",
            null,
            none,
            new VisibleDatasetRules(
                true,
                false,
                false,
                true,
                new VisibleDatasetRules.Library(Set.of(), Set.of(), null))),
        arguments(
            new SearchScope.OwnedByMe(),
            SearchView.DATASETS,
            "submission",
            null,
            none,
            new VisibleDatasetRules(
                false, false, false, false, new VisibleDatasetRules.OwnedByCaller())),
        arguments(
            new SearchScope.OwnedByMe(),
            SearchView.STUDIES,
            "submission",
            null,
            none,
            new VisibleDatasetRules(
                false, false, false, false, new VisibleDatasetRules.OwnedByCaller())),
        arguments(
            new SearchScope.Dacs(List.of(3)),
            SearchView.DATASETS,
            DATA_USE,
            null,
            none,
            new VisibleDatasetRules(
                false, false, false, false, new VisibleDatasetRules.Dacs(Set.of(3)))),
        arguments(
            new SearchScope.Study(42),
            SearchView.DATASETS,
            "library",
            null,
            none,
            new VisibleDatasetRules(true, true, false, false, new VisibleDatasetRules.Study(42))),
        arguments(
            new SearchScope.Study(42),
            SearchView.STUDIES,
            "header",
            null,
            none,
            new VisibleDatasetRules(true, true, false, false, new VisibleDatasetRules.Study(42))),
        arguments(
            new SearchScope.Datasets(List.of(101, 101)),
            SearchView.DATASETS,
            DATA_USE,
            null,
            ids,
            new VisibleDatasetRules(
                true, true, true, false, new VisibleDatasetRules.Datasets(Set.of(101)))),
        arguments(
            new SearchScope.Datasets(List.of(101)),
            SearchView.DATASETS,
            "detail",
            null,
            ids,
            new VisibleDatasetRules(
                true, true, false, false, new VisibleDatasetRules.Datasets(Set.of(101)))),
        arguments(
            new SearchScope.DatasetIdentifiers(List.of("DUOS-000101")),
            SearchView.DATASETS,
            DATA_USE,
            null,
            ids,
            new VisibleDatasetRules(
                true, true, true, false, new VisibleDatasetRules.Datasets(Set.of(101)))),
        arguments(
            new SearchScope.DatasetIdentifiers(List.of("DUOS-000101")),
            SearchView.DATASETS,
            "detail",
            null,
            ids,
            new VisibleDatasetRules(
                true, true, false, false, new VisibleDatasetRules.Datasets(Set.of(101)))));
  }

  @ParameterizedTest(name = "{0} in {1} with {2}")
  @MethodSource("scopeRules")
  void eachScopeGetsItsRules(
      SearchScope scope,
      SearchView rowView,
      String projection,
      Integer institutionId,
      Set<Integer> datasetIds,
      VisibleDatasetRules expected) {
    AuthorizedSearch search = search(rowView, scope, projection, institutionId, datasetIds);

    assertEquals(expected, search.rulesFor(rowView));
  }

  @Test
  void aCountsRequestUsesTheRulesOfEachRowView() {
    AuthorizedSearch search =
        search(SearchView.COUNTS, new SearchScope.Library(null), null, null, Set.of());

    assertTrue(search.rulesFor(SearchView.DATASETS).approvedRule());
    assertFalse(search.rulesFor(SearchView.STUDIES).approvedRule());
    assertThrows(IllegalArgumentException.class, () -> search.rulesFor(SearchView.COUNTS));
  }

  /** The parser refuses these requests today; the rules must not widen if it ever accepts one. */
  @ParameterizedTest
  @EnumSource(
      value = SearchView.class,
      names = {"STUDIES", "ASSETS"})
  void aStudyOrAssetRowGetsNoSubmittedDarGrant(SearchView rowView) {
    Set<Integer> ids = Set.of(101);
    VisibleDatasetRules datasetRules =
        new VisibleDatasetRules(true, true, false, false, new VisibleDatasetRules.Datasets(ids));

    assertEquals(
        new VisibleDatasetRules(
            false, false, false, false, new VisibleDatasetRules.Dacs(Set.of(3))),
        search(rowView, new SearchScope.Dacs(List.of(3)), DATA_USE, null, Set.of())
            .rulesFor(rowView));
    assertEquals(
        datasetRules,
        search(rowView, new SearchScope.Datasets(List.of(101)), DATA_USE, null, ids)
            .rulesFor(rowView));
    assertEquals(
        datasetRules,
        search(
                rowView,
                new SearchScope.DatasetIdentifiers(List.of("DUOS-000101")),
                DATA_USE,
                null,
                ids)
            .rulesFor(rowView));
  }

  @Test
  void aCountsRequestForDatasetIdsGetsNoSubmittedDarGrant() {
    AuthorizedSearch search =
        search(SearchView.COUNTS, new SearchScope.Datasets(List.of(101)), null, null, Set.of(101));

    assertEquals(
        new VisibleDatasetRules(
            true, true, false, false, new VisibleDatasetRules.Datasets(Set.of(101))),
        search.rulesFor(SearchView.DATASETS));
  }

  @Test
  void aBrandedLibraryGetsItsRules() {
    AuthorizedSearch search =
        search(SearchView.DATASETS, new SearchScope.Library("broad"), "library", null, Set.of());

    assertEquals(
        new VisibleDatasetRules(
            true,
            false,
            false,
            true,
            new VisibleDatasetRules.Library(
                Set.of("The Broad Institute of MIT and Harvard"),
                Set.of("The Broad Institute of MIT and Harvard"),
                null)),
        search.rulesFor(SearchView.DATASETS));
  }
}
