package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchKeyLevel.AGGREGATE;
import static org.broadinstitute.consent.http.service.search.SearchKeyLevel.ASSET_ROW;
import static org.broadinstitute.consent.http.service.search.SearchKeyLevel.DATASET;
import static org.broadinstitute.consent.http.service.search.SearchKeyLevel.STUDY;
import static org.broadinstitute.consent.http.service.search.SearchKeyLevel.STUDY_ASSET;
import static org.broadinstitute.consent.http.service.search.SearchRangeBound.GTE;
import static org.broadinstitute.consent.http.service.search.SearchRangeBound.LTE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SearchKeyLevelTest {

  /** A dataset key reads one dataset in each result, also as a filter of an asset tab. */
  @ParameterizedTest
  @EnumSource(DatasetSearchKey.class)
  void testDatasetKeyReadsADataset(DatasetSearchKey key) {
    assertEquals(DATASET, SearchFieldRegistry.level(key, null));
    assertEquals(DATASET, SearchFieldRegistry.level(key, SearchAssetType.MODELS));
  }

  /** On the tab of its type an asset filter reads the row. In each other result it does not. */
  @ParameterizedTest
  @EnumSource(AssetFilterKey.class)
  void testAssetFilterKeyReadsTheRowOnlyOnItsOwnTab(AssetFilterKey key) {
    assertEquals(STUDY_ASSET, SearchFieldRegistry.level(key, null));
    for (SearchAssetType resultType : SearchAssetType.values()) {
      assertEquals(
          key.rowFilterOf(resultType) ? ASSET_ROW : STUDY_ASSET,
          SearchFieldRegistry.level(key, resultType),
          resultType.typeName());
    }
  }

  /** Only a study sort key is an aggregate, and only a count has no field to read. */
  @ParameterizedTest
  @EnumSource(StudySortKey.class)
  void testStudySortKeyIsAnAggregateOrAStudyField(StudySortKey key) {
    boolean aggregate =
        Set.of(StudySortKey.TOTAL_PARTICIPANTS, StudySortKey.DATASET_COUNT).contains(key);

    assertEquals(aggregate ? AGGREGATE : STUDY, SearchFieldRegistry.level(key, null));
    if (key.paths().isEmpty()) {
      assertEquals(StudySortKey.DATASET_COUNT, key);
    }
    if (!aggregate) {
      assertTrue(key.paths().getFirst().startsWith("study."), key.key());
    }
  }

  /** An asset sort key reads the row, but the study name is a field of the study. */
  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testAssetSortKeyReadsTheRowOrTheStudyName(SearchAssetType assetType) {
    for (AssetSortKey key : AssetSortKey.of(assetType)) {
      assertEquals(
          key.key().equals("studyName") ? STUDY : ASSET_ROW,
          SearchFieldRegistry.level(key, assetType),
          key.key());
    }
  }

  /** Each key with two fields is a date range: the lower bound reads the start date. */
  @ParameterizedTest
  @EnumSource(AssetFilterKey.class)
  void testRangeBoundReadsItsField(AssetFilterKey key) {
    String prefix = "study.assets." + key.assetType().sourceList() + ".";
    if (key.filterMatch().orElseThrow() != SearchFilterMatch.RANGE) {
      assertEquals(1, key.paths().size(), key.key());
      assertThrows(IllegalArgumentException.class, () -> key.path(GTE));
    } else if (key.paths().size() == 2) {
      assertEquals(SearchValueType.DATE, key.type());
      assertEquals(prefix + "startDate", key.path(GTE));
      assertEquals(prefix + "endDate", key.path(LTE));
    } else {
      assertEquals(key.paths().getFirst(), key.path(GTE));
      assertEquals(key.paths().getFirst(), key.path(LTE));
    }
  }

  /** A range with one bound reads one field, so no bound is not the upper bound. */
  @Test
  void testRangePathNeedsABound() {
    assertThrows(NullPointerException.class, () -> AssetFilterKey.TRIAL_DATES.path(null));
  }

  @Test
  void testTwoFieldRangeKeysAreTheTwoOfTheDocument() {
    assertEquals(2, AssetFilterKey.TRIAL_DATES.paths().size());
    assertEquals(2, AssetFilterKey.FUNDING_DATE.paths().size());
  }

  /**
   * The dac filter and facet read the name that the DAC has now, so a facet value finds its own
   * rows again. Each other operation on a key reads the document, and the two aggregates of a study
   * are computed.
   */
  @Test
  void testOnlyTheDacFilterAndFacetReadALiveTable() {
    Set<SearchKey> computed = Set.of(StudySortKey.TOTAL_PARTICIPANTS, StudySortKey.DATASET_COUNT);
    Stream<SearchKey> keys =
        Stream.of(
                Arrays.stream(DatasetSearchKey.values()),
                Arrays.stream(StudySortKey.values()),
                Arrays.stream(AssetFilterKey.values()),
                Arrays.stream(SearchAssetType.values())
                    .flatMap(assetType -> AssetSortKey.of(assetType).stream()))
            .flatMap(stream -> stream);

    keys.forEach(
        key -> {
          for (SearchOperation operation : key.operations()) {
            SearchKeySource expected = SearchKeySource.DOCUMENT;
            if (key == DatasetSearchKey.DAC
                || (operation == SearchOperation.SORT
                    && Set.of(
                            DatasetSearchKey.DATASET_NAME,
                            DatasetSearchKey.DATASET_IDENTIFIER,
                            DatasetSearchKey.STUDY_NAME)
                        .contains(key))) {
              expected = SearchKeySource.LIVE_TABLE;
            } else if (computed.contains(key)) {
              expected = SearchKeySource.COMPUTED;
            }
            assertEquals(expected, SearchFieldRegistry.source(key, operation), key.key());
          }
        });
    assertEquals(
        Set.of(SearchOperation.FILTER, SearchOperation.FACET, SearchOperation.SORT),
        DatasetSearchKey.DAC.operations());
    assertEquals(
        SearchFieldRegistry.source(DatasetSearchKey.DAC, SearchOperation.FILTER),
        SearchFieldRegistry.source(DatasetSearchKey.DAC, SearchOperation.FACET));
    assertEquals(
        SearchKeySource.LIVE_TABLE,
        SearchFieldRegistry.source(DatasetSearchKey.DAC, SearchOperation.SORT));
    assertEquals(
        SearchKeySource.DOCUMENT,
        SearchFieldRegistry.source(DatasetSearchKey.PARTICIPANT_COUNT, SearchOperation.SORT));
  }
}
