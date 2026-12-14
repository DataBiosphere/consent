package org.broadinstitute.consent.http.service.search;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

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

  private static final Map<SearchView, Map<String, SearchKey>> KEYS =
      Map.of(SearchView.DATASETS, byName(DatasetSearchKey.values()));

  private SearchFieldRegistry() {}

  /**
   * The key that the request names, if the view permits the operation on it.
   *
   * @throws SearchFieldException for a key that the view does not have or that does not permit the
   *     operation. The two cases get the same message.
   * @throws IllegalArgumentException for an operation that takes no key from the request
   */
  static SearchKey require(SearchView view, SearchOperation operation, String key) {
    if (!KEY_OPERATIONS.contains(operation)) {
      throw new IllegalArgumentException("A request names no key for " + operation);
    }
    if (key == null) {
      throw SearchFieldException.missingKey(operation);
    }
    SearchKey found = KEYS.getOrDefault(view, Map.of()).get(key);
    if (found == null || !found.operations().contains(operation)) {
      throw SearchFieldException.unknownKey(operation, key);
    }
    return found;
  }

  private static Map<String, SearchKey> byName(SearchKey[] keys) {
    return Arrays.stream(keys)
        .collect(Collectors.toUnmodifiableMap(SearchKey::key, Function.identity()));
  }
}
