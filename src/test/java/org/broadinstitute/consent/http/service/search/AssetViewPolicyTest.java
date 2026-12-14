package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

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
import org.junit.jupiter.params.provider.ValueSource;

/** docs/plans/typed-search-assets-registry.md, sections 1 and 2. */
class AssetViewPolicyTest {

  static Stream<Arguments> scopes() {
    return Stream.of(
        Arguments.of(new FullLibrary(), "library"),
        Arguments.of(new Library(Set.of("tag"), Set.of(), null), "library"),
        Arguments.of(new OwnedByCaller(), "ownedByMe"));
  }

  static Stream<Arguments> refusedScopes() {
    return Stream.of(
        Arguments.of(new Study(42), "Scope not accepted by view assets: studyId"),
        Arguments.of(new Dacs(Set.of(3)), "Scope not accepted by view assets: dacIds"),
        Arguments.of(new Datasets(Set.of(10)), "Scope not accepted by view assets: datasetIds"));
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

    assertEquals("Unknown assetType: " + requested, e.getMessage());
  }

  @Test
  void testMissingAssetTypeIsRefused() {
    SearchFieldException e =
        assertThrows(SearchFieldException.class, () -> AssetViewPolicy.requireAssetType(null));

    assertEquals("Missing assetType", e.getMessage());
  }

  @Test
  void testLongAssetTypeIsCutInTheMessage() {
    String requested = "x".repeat(200);

    SearchFieldException e =
        assertThrows(SearchFieldException.class, () -> AssetViewPolicy.requireAssetType(requested));

    assertEquals("Unknown assetType: " + "x".repeat(64) + "…", e.getMessage());
  }

  @ParameterizedTest
  @MethodSource("scopes")
  void testScopeOfTheViewTakesTheRowProjection(Scope scope, String scopeName) {
    assertDoesNotThrow(() -> AssetViewPolicy.requireScope(scope));
    assertDoesNotThrow(() -> AssetViewPolicy.requireProjection(scope, null));
    assertDoesNotThrow(() -> AssetViewPolicy.requireProjection(scope, "row"));
  }

  /** The view has one projection. It does not take a projection of a different view. */
  @ParameterizedTest
  @ValueSource(strings = {"Row", "library", "submission", "header", "detail", "dataUse", ""})
  void testProjectionThatIsNotRowIsRefused(String requested) {
    for (Arguments arguments : scopes().toList()) {
      Scope scope = (Scope) arguments.get()[0];

      SearchFieldException e =
          assertThrows(
              SearchFieldException.class,
              () -> AssetViewPolicy.requireProjection(scope, requested));

      assertEquals(
          "Projection not permitted for scope %s: %s".formatted(arguments.get()[1], requested),
          e.getMessage());
    }
  }

  @ParameterizedTest
  @MethodSource("refusedScopes")
  void testScopeOfADifferentViewIsRefused(Scope scope, String message) {
    SearchFieldException e =
        assertThrows(SearchFieldException.class, () -> AssetViewPolicy.requireScope(scope));

    assertEquals(message, e.getMessage());
    assertThrows(SearchFieldException.class, () -> AssetViewPolicy.requireProjection(scope, "row"));
  }

  @Test
  void testDacLibraryScopeIsNotASearchScope() {
    Scope dashboard = new DacLibrary(Set.of(1));

    assertThrows(IllegalArgumentException.class, () -> AssetViewPolicy.requireScope(dashboard));
    assertThrows(
        IllegalArgumentException.class, () -> AssetViewPolicy.requireProjection(dashboard, null));
  }
}
