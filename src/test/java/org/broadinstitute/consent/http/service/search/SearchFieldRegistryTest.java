package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchFilterMatch.ONE_OF;
import static org.broadinstitute.consent.http.service.search.SearchFilterMatch.ONE_OF_IGNORE_CASE;
import static org.broadinstitute.consent.http.service.search.SearchFilterMatch.RANGE;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FACET;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FILTER;
import static org.broadinstitute.consent.http.service.search.SearchOperation.SORT;
import static org.broadinstitute.consent.http.service.search.SearchValueType.BOOLEAN;
import static org.broadinstitute.consent.http.service.search.SearchValueType.NUMBER;
import static org.broadinstitute.consent.http.service.search.SearchValueType.TEXT;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.EnumSet;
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

class SearchFieldRegistryTest {

  /** The key table of docs/plans/typed-search-datasets-registry.md, section 1. */
  static Stream<Arguments> datasetKeys() {
    return Stream.of(
        row("datasetName", TEXT, false, null, Set.of(SORT), "datasetName"),
        row("datasetIdentifier", TEXT, false, null, Set.of(SORT), "datasetIdentifier"),
        row("studyName", TEXT, false, null, Set.of(SORT), "study.studyName"),
        row(
            "accessManagement",
            TEXT,
            false,
            ONE_OF,
            Set.of(FILTER, FACET, SORT),
            "accessManagement"),
        row(
            "dataUse",
            TEXT,
            true,
            ONE_OF_IGNORE_CASE,
            Set.of(FILTER, FACET),
            "dataUse.primary.code"),
        row(
            "dataUseModifiers",
            TEXT,
            true,
            ONE_OF_IGNORE_CASE,
            Set.of(FILTER, FACET),
            "dataUse.secondary.code"),
        row("dataType", TEXT, true, ONE_OF_IGNORE_CASE, Set.of(FILTER, FACET), "study.dataTypes"),
        row("dac", TEXT, false, ONE_OF_IGNORE_CASE, Set.of(FILTER, FACET, SORT), "dac.dacName"),
        row("participantCount", NUMBER, false, RANGE, Set.of(FILTER, SORT), "participantCount"),
        row("soApprovalModel", TEXT, false, ONE_OF, Set.of(FILTER), "soApprovalModel"),
        row("instantApproval", BOOLEAN, false, ONE_OF, Set.of(FILTER), "instantApprovalEligible"));
  }

  private static Arguments row(
      String key,
      SearchValueType type,
      boolean list,
      SearchFilterMatch match,
      Set<SearchOperation> operations,
      String path) {
    return Arguments.of(key, type, list, Optional.ofNullable(match), operations, path);
  }

  @ParameterizedTest
  @MethodSource("datasetKeys")
  void testDatasetKeyMatchesTheRegistryDocument(
      String key,
      SearchValueType type,
      boolean list,
      Optional<SearchFilterMatch> match,
      Set<SearchOperation> operations,
      String path) {
    SearchKey found =
        SearchFieldRegistry.require(SearchView.DATASETS, operations.iterator().next(), key);

    assertAll(
        () -> assertEquals(key, found.key()),
        () -> assertEquals(type, found.type()),
        () -> assertEquals(list, found.list()),
        () -> assertEquals(match, found.filterMatch()),
        () -> assertEquals(operations, found.operations()),
        () -> assertEquals(List.of(path), found.paths()));
  }

  @ParameterizedTest
  @MethodSource("datasetKeys")
  void testDatasetKeyPermitsOnlyItsOperations(
      String key,
      SearchValueType type,
      boolean list,
      Optional<SearchFilterMatch> match,
      Set<SearchOperation> operations,
      String path) {
    for (SearchOperation operation : EnumSet.of(FILTER, SORT, FACET)) {
      if (operations.contains(operation)) {
        assertEquals(key, SearchFieldRegistry.require(SearchView.DATASETS, operation, key).key());
      } else {
        assertDenied(SearchView.DATASETS, operation, key);
      }
    }
  }

  /** A key added to the code without a row in the document fails here. */
  @Test
  void testDatasetKeysAreExactlyTheDocumentedKeys() {
    Set<String> documented =
        datasetKeys().map(arguments -> (String) arguments.get()[0]).collect(Collectors.toSet());
    Set<String> registered =
        Arrays.stream(DatasetSearchKey.values())
            .map(DatasetSearchKey::key)
            .collect(Collectors.toSet());

    assertEquals(documented, registered);
  }

  /**
   * Personal data fields, document paths, and keys with other letter case are not keys: no filter,
   * sort, or facet reads them.
   */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "dataTyp",
        "DataType",
        "datatype",
        " dataType",
        "",
        "piName",
        "study.piName",
        "dataCustodianEmail",
        "study.dataCustodianEmail",
        "study.dataSubmitterEmail",
        "createUserDisplayName",
        "submitter.displayName",
        "dac.dacEmail",
        "study.dataTypes",
        "dataUse.primary.code",
        "data",
        "study.data",
        "*"
      })
  void testUnknownKeyIsDeniedForEachOperation(String key) {
    for (SearchOperation operation : EnumSet.of(FILTER, SORT, FACET)) {
      assertDenied(SearchView.DATASETS, operation, key);
    }
  }

  /** A view gets its keys in its own change. Until then each key is denied. */
  @ParameterizedTest
  @EnumSource(
      value = SearchView.class,
      names = {"DATASETS", "STUDIES", "COUNTS"},
      mode = EnumSource.Mode.EXCLUDE)
  void testAssetsViewTakesNoKeyWithoutAnAssetType(SearchView view) {
    assertDenied(view, FILTER, "dataType");
  }

  @Test
  void testDeniedMessageNamesTheOperationAndTheKey() {
    SearchFieldException e =
        assertThrows(
            SearchFieldException.class,
            () -> SearchFieldRegistry.require(SearchView.DATASETS, FILTER, "dataTyp"));

    assertEquals("Unknown filter key: dataTyp", e.getMessage());
  }

  @Test
  void testDeniedMessageCutsALongKey() {
    int max = SearchFieldException.MAX_ECHOED_LENGTH;
    String longKey = "😀".repeat(max + 1);
    SearchFieldException e =
        assertThrows(
            SearchFieldException.class,
            () -> SearchFieldRegistry.require(SearchView.DATASETS, SORT, longKey));

    assertEquals("Unknown sort key: " + "😀".repeat(max) + "…", e.getMessage());
  }

  @Test
  void testMissingKeyIsDenied() {
    SearchFieldException e =
        assertThrows(
            SearchFieldException.class,
            () -> SearchFieldRegistry.require(SearchView.DATASETS, FACET, null));

    assertEquals("Missing facet key", e.getMessage());
  }

  /** A request names no key for these two operations, so a lookup is an error in the server. */
  @ParameterizedTest
  @EnumSource(
      value = SearchOperation.class,
      names = {"RETURN", "SEARCH"})
  void testOperationWithoutRequestKeysIsRefused(SearchOperation operation) {
    assertThrows(
        IllegalArgumentException.class,
        () -> SearchFieldRegistry.require(SearchView.DATASETS, operation, "datasetName"));
  }

  @Test
  void testRequireReturnsTheRegisteredKey() {
    assertSame(DatasetSearchKey.DAC, SearchFieldRegistry.require(SearchView.DATASETS, SORT, "dac"));
  }

  private static void assertDenied(SearchView view, SearchOperation operation, String key) {
    assertThrows(
        SearchFieldException.class,
        () -> SearchFieldRegistry.require(view, operation, key),
        () -> "%s %s on %s".formatted(view, operation, key));
  }
}
