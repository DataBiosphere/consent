package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchAssetType.BIOSPECIMENS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.MODELS;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FACET;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FILTER;
import static org.broadinstitute.consent.http.service.search.SearchOperation.SORT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The views that accept the asset keys: docs/plans/typed-search-assets-registry.md, section 4. */
class AssetKeyRegistryTest {

  /** In the two dataset views each asset key is a study filter, and no asset key is a facet. */
  @ParameterizedTest
  @EnumSource(AssetFilterKey.class)
  void testKeyIsAFilterOnlyInTheDatasetAndStudyViews(AssetFilterKey key) {
    String name = key.key();
    for (SearchView view : List.of(SearchView.DATASETS, SearchView.STUDIES)) {
      assertSame(key, SearchFieldRegistry.require(view, FILTER, name));
      assertDenied(() -> SearchFieldRegistry.require(view, FACET, name));
      assertDenied(() -> SearchFieldRegistry.require(view, SORT, name));
    }
  }

  /** On each asset tab each asset key is a filter. Only a key of the tab's type can be a facet. */
  @ParameterizedTest
  @EnumSource(AssetFilterKey.class)
  void testKeyIsAFacetOnlyOnTheTabOfItsType(AssetFilterKey key) {
    String name = key.key();
    for (SearchAssetType tab : SearchAssetType.values()) {
      assertSame(key, SearchFieldRegistry.requireAssetKey(tab, FILTER, name));
      assertEquals(tab == key.assetType(), key.rowFilterOf(tab));
      if (tab == key.assetType() && key.operations().contains(FACET)) {
        assertSame(key, SearchFieldRegistry.requireAssetKey(tab, FACET, name));
      } else {
        assertDenied(() -> SearchFieldRegistry.requireAssetKey(tab, FACET, name));
      }
      assertDenied(() -> SearchFieldRegistry.requireAssetKey(tab, SORT, name));
    }
  }

  /**
   * The dataset keys narrow the studies of an asset tab. They are not facets or sorts of it: a sort
   * key of the tab with the name of a dataset key is the key of the asset type.
   */
  @ParameterizedTest
  @EnumSource(DatasetSearchKey.class)
  void testDatasetKeyIsAStudyFilterOfAnAssetTab(DatasetSearchKey key) {
    String name = key.key();
    if (key.operations().contains(FILTER)) {
      assertSame(key, SearchFieldRegistry.requireAssetKey(MODELS, FILTER, name));
    } else {
      assertDenied(() -> SearchFieldRegistry.requireAssetKey(MODELS, FILTER, name));
    }
    assertDenied(() -> SearchFieldRegistry.requireAssetKey(MODELS, FACET, name));
    if (Set.of("studyName", "accessManagement").contains(name)) {
      assertInstanceOf(AssetSortKey.class, SearchFieldRegistry.requireAssetKey(MODELS, SORT, name));
    } else {
      assertDenied(() -> SearchFieldRegistry.requireAssetKey(MODELS, SORT, name));
    }
  }

  @Test
  void testUnknownKeyIsDeniedOnAnAssetTab() {
    SearchFieldException e =
        assertThrows(
            SearchFieldException.class,
            () -> SearchFieldRegistry.requireAssetKey(MODELS, FACET, "publicationJournal"));

    assertEquals("Unknown facet key: publicationJournal", e.getMessage());
    assertDenied(() -> SearchFieldRegistry.requireAssetKey(MODELS, FILTER, "maintainerEmail"));
    assertDenied(() -> SearchFieldRegistry.requireAssetKey(BIOSPECIMENS, FILTER, "donorId"));
    assertDenied(() -> SearchFieldRegistry.requireAssetKey(MODELS, FILTER, null));
  }

  /**
   * The datasets view takes asset filters in the dataset scope too. A row that the user sees only
   * through a submitted DAR is not read by them, so a filter shows no asset of a hidden study.
   */
  @ParameterizedTest
  @EnumSource(AssetFilterKey.class)
  void testAssetKeyDoesNotReadARowWithOnlyTheDarGrant(AssetFilterKey key) {
    assertFalse(DatasetRowClass.SUBMITTED_DAR_ONLY.reads(key, FILTER));
    assertTrue(DatasetRowClass.FULL.reads(key, FILTER));
  }

  private static void assertDenied(Executable lookup) {
    assertThrows(SearchFieldException.class, lookup);
  }
}
