package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchOperation.FACET;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FILTER;
import static org.broadinstitute.consent.http.service.search.SearchOperation.SORT;
import static org.broadinstitute.consent.http.service.search.SearchValueType.NUMBER;
import static org.broadinstitute.consent.http.service.search.SearchValueType.TEXT;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** The keys of docs/plans/typed-search-studies.md, section 2. */
class StudySearchKeyTest {

  static Stream<Arguments> sortKeys() {
    return Stream.of(
        Arguments.of("studyName", TEXT, false, List.of("study.studyName"), null),
        Arguments.of("totalParticipants", NUMBER, false, List.of("participantCount"), null),
        Arguments.of("datasetCount", NUMBER, false, List.of(), null),
        Arguments.of("phenotype", TEXT, false, List.of("study.phenotype"), null),
        Arguments.of("species", TEXT, false, List.of("study.species"), null),
        Arguments.of("piName", TEXT, false, List.of("study.piName"), "piName"),
        Arguments.of(
            "dataCustodianEmail",
            TEXT,
            true,
            List.of("study.dataCustodianEmail"),
            "dataCustodianEmail"));
  }

  @ParameterizedTest
  @MethodSource("sortKeys")
  void testSortKeyMatchesTheStudiesDocument(
      String key, SearchValueType type, boolean list, List<String> paths, String personalField) {
    SearchKey found = SearchFieldRegistry.require(SearchView.STUDIES, SORT, key);

    assertAll(
        () -> assertEquals(key, found.key()),
        () -> assertEquals(type, found.type()),
        () -> assertEquals(list, found.list()),
        () -> assertEquals(Optional.empty(), found.filterMatch()),
        () -> assertEquals(Set.of(SORT), found.operations()),
        () -> assertEquals(paths, found.paths()),
        () ->
            assertEquals(
                Optional.ofNullable(personalField), ((StudySortKey) found).personalField()));
  }

  /** A key added to the code without a row in the document fails here. */
  @Test
  void testSortKeysAreExactlyTheDocumentedKeys() {
    Set<String> documented =
        sortKeys().map(arguments -> (String) arguments.get()[0]).collect(Collectors.toSet());
    Set<String> registered =
        Arrays.stream(StudySortKey.values()).map(StudySortKey::key).collect(Collectors.toSet());

    assertEquals(documented, registered);
  }

  /** A sort key of a study reads no filter and no facet, so no bucket shows a PI name or email. */
  @ParameterizedTest
  @EnumSource(StudySortKey.class)
  void testSortKeyIsNotAFilterOrFacetKey(StudySortKey key) {
    assertDenied(SearchView.STUDIES, FILTER, key.key());
    assertDenied(SearchView.STUDIES, FACET, key.key());
  }

  /** These sort keys of a study are not sort keys of the datasets view. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "totalParticipants",
        "datasetCount",
        "phenotype",
        "species",
        "piName",
        "dataCustodianEmail"
      })
  void testStudySortKeyIsDeniedInTheDatasetsView(String key) {
    assertDenied(SearchView.DATASETS, SORT, key);
  }

  /** The studies view takes the filter and facet keys of the datasets view, not its sort keys. */
  @ParameterizedTest
  @EnumSource(DatasetSearchKey.class)
  void testDatasetKeyKeepsItsFilterAndFacetInTheStudiesView(DatasetSearchKey key) {
    for (SearchOperation operation : List.of(FILTER, FACET)) {
      if (key.operations().contains(operation)) {
        assertSame(key, SearchFieldRegistry.require(SearchView.STUDIES, operation, key.key()));
      } else {
        assertDenied(SearchView.STUDIES, operation, key.key());
      }
    }
    if (key != DatasetSearchKey.STUDY_NAME) {
      assertDenied(SearchView.STUDIES, SORT, key.key());
    }
  }

  @Test
  void testStudyNameSortIsTheStudyKeyInTheStudiesView() {
    assertSame(
        StudySortKey.STUDY_NAME,
        SearchFieldRegistry.require(SearchView.STUDIES, SORT, "studyName"));
    assertSame(
        DatasetSearchKey.STUDY_NAME,
        SearchFieldRegistry.require(SearchView.DATASETS, SORT, "studyName"));
  }

  @Test
  void testDeniedMessageNamesTheKey() {
    SearchFieldException e =
        assertThrows(
            SearchFieldException.class,
            () -> SearchFieldRegistry.require(SearchView.STUDIES, SORT, "datasetName"));

    assertEquals("Unknown sort key: datasetName", e.getMessage());
  }

  private static void assertDenied(SearchView view, SearchOperation operation, String key) {
    assertThrows(
        SearchFieldException.class,
        () -> SearchFieldRegistry.require(view, operation, key),
        () -> "%s %s on %s".formatted(view, operation, key));
  }
}
