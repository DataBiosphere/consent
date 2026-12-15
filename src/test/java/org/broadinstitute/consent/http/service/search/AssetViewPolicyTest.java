package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

/** docs/plans/typed-search-assets-registry.md, sections 1 and 2. */
class AssetViewPolicyTest {

  static Stream<Arguments> scopes() {
    return Stream.of(
        Arguments.of(new SearchScope.Library(null), "library"),
        Arguments.of(new SearchScope.Library("broad"), "library"),
        Arguments.of(new SearchScope.OwnedByMe(), "ownedByMe"));
  }

  static Stream<Arguments> refusedScopes() {
    return Stream.of(
        Arguments.of(new SearchScope.Study(42), "Scope not accepted by view assets: studyId"),
        Arguments.of(new SearchScope.Dacs(List.of(3)), "Scope not accepted by view assets: dacIds"),
        Arguments.of(
            new SearchScope.Datasets(List.of(10)), "Scope not accepted by view assets: datasetIds"),
        Arguments.of(
            new SearchScope.DatasetIdentifiers(List.of("DUOS-1")),
            "Scope not accepted by view assets: datasetIdentifiers"));
  }

  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testAssetTypeOfTheRequestIsFound(SearchAssetType assetType) {
    assertSame(assetType, AssetViewPolicy.requireAssetType(assetType.typeName()));
  }

  /** The value is compared with regard to case, and the source list name is not a type name. */
  @ParameterizedTest
  @ValueSource(strings = {"Models", "MODELS", "clinicalTrials", "funding", "datasets", "", " "})
  void testUnknownAssetTypeIsRefused(String requested) {
    SearchFieldException e =
        assertThrows(SearchFieldException.class, () -> AssetViewPolicy.requireAssetType(requested));

    assertEquals("Unknown asset type: " + requested, e.getMessage());
  }

  @Test
  void testMissingAssetTypeIsRefused() {
    SearchFieldException e =
        assertThrows(SearchFieldException.class, () -> AssetViewPolicy.requireAssetType(null));

    assertEquals("Missing field: assetType", e.getMessage());
  }

  @Test
  void testLongAssetTypeIsCutInTheMessage() {
    String requested = "x".repeat(200);

    SearchFieldException e =
        assertThrows(SearchFieldException.class, () -> AssetViewPolicy.requireAssetType(requested));

    assertEquals("Unknown asset type: " + "x".repeat(64) + "…", e.getMessage());
  }

  @ParameterizedTest
  @MethodSource("scopes")
  void testScopeOfTheViewTakesTheRowProjection(SearchScope scope, String scopeName) {
    assertDoesNotThrow(() -> AssetViewPolicy.requireScope(scope));
    assertDoesNotThrow(
        () -> AssetViewPolicy.requireProjection(scope, SearchAssetType.MODELS, null));
    assertDoesNotThrow(
        () -> AssetViewPolicy.requireProjection(scope, SearchAssetType.MODELS, "row"));
  }

  /** The view has one projection. It does not take a projection of a different view. */
  @ParameterizedTest
  @ValueSource(strings = {"Row", "library", "submission", "header", "detail", "dataUse", ""})
  void testProjectionThatIsNotRowIsRefused(String requested) {
    for (Arguments arguments : scopes().toList()) {
      SearchScope scope = (SearchScope) arguments.get()[0];

      SearchFieldException e =
          assertThrows(
              SearchFieldException.class,
              () -> AssetViewPolicy.requireProjection(scope, SearchAssetType.MODELS, requested));

      assertEquals("Unknown projection for models: " + requested, e.getMessage());
    }
  }

  @ParameterizedTest
  @MethodSource("refusedScopes")
  void testScopeOfADifferentViewIsRefused(SearchScope scope, String message) {
    SearchFieldException e =
        assertThrows(SearchFieldException.class, () -> AssetViewPolicy.requireScope(scope));

    assertEquals(message, e.getMessage());
    assertThrows(
        SearchFieldException.class,
        () -> AssetViewPolicy.requireProjection(scope, SearchAssetType.MODELS, "row"));
  }
}
