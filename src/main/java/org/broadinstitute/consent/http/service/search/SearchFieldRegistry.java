package org.broadinstitute.consent.http.service.search;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The keys that each view of typed search permits, and the operations that each key permits. A key
 * that is not here is denied, and so is an operation that the key does not name.
 *
 * <p>This is the key check only. The caller must authorize the scope first, so that a user who
 * cannot use a scope learns nothing about the keys (typed search contract, section 9).
 */
public final class SearchFieldRegistry {

  /** The operations for which a request names a key. */
  private static final Set<SearchOperation> KEY_OPERATIONS =
      EnumSet.of(SearchOperation.FILTER, SearchOperation.SORT, SearchOperation.FACET);

  /**
   * The filter keys of each result: the dataset keys and the keys of each asset type. In the two
   * dataset views, and on the tab of a different type, an asset key narrows the studies.
   */
  private static final Map<String, SearchKey> FILTER_KEYS =
      permitting(
          SearchOperation.FILTER,
          Stream.concat(
                  Arrays.stream(DatasetSearchKey.values()), Arrays.stream(AssetFilterKey.values()))
              .toArray(SearchKey[]::new));

  /** The keys of each view for each operation. The studies view has its own sort keys. */
  private static final Map<SearchView, Map<SearchOperation, Map<String, SearchKey>>> KEYS =
      Map.of(
          SearchView.DATASETS,
          Map.of(
              SearchOperation.FILTER, FILTER_KEYS,
              SearchOperation.FACET, permitting(SearchOperation.FACET, DatasetSearchKey.values()),
              SearchOperation.SORT, permitting(SearchOperation.SORT, DatasetSearchKey.values())),
          SearchView.STUDIES,
          Map.of(
              SearchOperation.FILTER, FILTER_KEYS,
              SearchOperation.FACET, permitting(SearchOperation.FACET, DatasetSearchKey.values()),
              SearchOperation.SORT, permitting(SearchOperation.SORT, StudySortKey.values())),
          // The counts view has no facet and no sort.
          SearchView.COUNTS,
          Map.of(SearchOperation.FILTER, FILTER_KEYS));

  private SearchFieldRegistry() {}

  /**
   * The key that the request names, if the view permits the operation on it. It denies each key of
   * the {@code assets} view, which takes its keys from {@link #requireAssetKey}.
   *
   * @throws SearchFieldException for a key that the view does not have or that does not permit the
   *     operation. The two cases get the same message.
   * @throws IllegalArgumentException for an operation that takes no key from the request
   */
  static SearchKey require(SearchView view, SearchOperation operation, String key) {
    return found(
        operation, key, KEYS.getOrDefault(view, Map.of()).getOrDefault(operation, Map.of()));
  }

  /**
   * The key that a request of the {@code assets} view names, if the asset type permits the
   * operation on it. A filter can name each filter key. A facet can name only a facet key of the
   * asset type, and a sort only a sort key of the asset type.
   *
   * @param assetType The asset type of the request. The parser must refuse an unknown type first.
   * @throws SearchFieldException for a key that the asset type does not permit for the operation
   * @throws IllegalArgumentException for an operation that takes no key from the request
   */
  static SearchKey requireAssetKey(
      SearchAssetType assetType, SearchOperation operation, String key) {
    Map<String, SearchKey> keys =
        switch (operation) {
          case FILTER -> FILTER_KEYS;
          case FACET ->
              permitting(
                  SearchOperation.FACET,
                  Arrays.stream(AssetFilterKey.values())
                      .filter(assetKey -> assetKey.assetType() == assetType)
                      .toArray(SearchKey[]::new));
          case SORT ->
              permitting(
                  SearchOperation.SORT, AssetSortKey.of(assetType).toArray(SearchKey[]::new));
          default -> Map.of();
        };
    return found(operation, key, keys);
  }

  /**
   * What an operation on the key reads in a result. This is not a permission check: {@link
   * #require} or {@link #requireAssetKey} comes first.
   *
   * @param resultType The asset type of the rows of the result, or null for a result of datasets or
   *     studies. For a total of the {@code counts} view, the asset type of the total.
   */
  static SearchKeyLevel level(SearchKey key, SearchAssetType resultType) {
    return switch (key) {
      case DatasetSearchKey _ -> SearchKeyLevel.DATASET;
      case StudySortKey sort -> sort.aggregate() ? SearchKeyLevel.AGGREGATE : SearchKeyLevel.STUDY;
      case AssetFilterKey filter ->
          filter.rowFilterOf(resultType) ? SearchKeyLevel.ASSET_ROW : SearchKeyLevel.STUDY_ASSET;
      case AssetSortKey sort ->
          sort.paths().getFirst().startsWith("study.assets.")
              ? SearchKeyLevel.ASSET_ROW
              : SearchKeyLevel.STUDY;
    };
  }

  private static final Set<SearchKey> LIVE_SORTS =
      Set.of(
          DatasetSearchKey.DATASET_NAME,
          DatasetSearchKey.DATASET_IDENTIFIER,
          DatasetSearchKey.STUDY_NAME,
          DatasetSearchKey.DAC);

  /**
   * Where an operation on the key gets its value. The filter and the facet of the {@code dac} key
   * read the name that the DAC has now, so a facet value finds its own rows again as a filter
   * value. The sorts of the {@code datasets} view on a name or the identifier read the live tables
   * too, so their order can differ from the names of a document that is not yet rebuilt.
   */
  static SearchKeySource source(SearchKey key, SearchOperation operation) {
    if (key == DatasetSearchKey.DAC
        && (operation == SearchOperation.FILTER || operation == SearchOperation.FACET)) {
      return SearchKeySource.LIVE_TABLE;
    }
    if (operation == SearchOperation.SORT && LIVE_SORTS.contains(key)) {
      return SearchKeySource.LIVE_TABLE;
    }
    if (key instanceof StudySortKey sort && sort.aggregate()) {
      return SearchKeySource.COMPUTED;
    }
    return SearchKeySource.DOCUMENT;
  }

  private static SearchKey found(
      SearchOperation operation, String key, Map<String, SearchKey> keys) {
    if (!KEY_OPERATIONS.contains(operation)) {
      throw new IllegalArgumentException("A request names no key for " + operation);
    }
    if (key == null) {
      throw SearchFieldException.missingKey(operation);
    }
    SearchKey found = keys.get(key);
    if (found == null) {
      throw SearchFieldException.unknownKey(operation, key);
    }
    return found;
  }

  private static Map<String, SearchKey> permitting(SearchOperation operation, SearchKey[] keys) {
    return Arrays.stream(keys)
        .filter(key -> key.operations().contains(operation))
        .collect(Collectors.toUnmodifiableMap(SearchKey::key, Function.identity()));
  }
}
