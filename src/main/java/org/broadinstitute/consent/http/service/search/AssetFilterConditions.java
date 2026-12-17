package org.broadinstitute.consent.http.service.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.models.dataset_registration_v1.ConsentGroup.AccessManagement;

/**
 * The asset filters of a request as the conditions that {@code AssetFilterDAO} reads, in JSON. Each
 * condition reads one field of the entries of one asset list:
 *
 * <ul>
 *   <li>{@code list}: the list in {@code study.assets}
 *   <li>{@code path}: the field in an entry, as a JSON path from the server's own keys: strict for
 *       a single value, lax for a list
 *   <li>{@code match}: {@code contains}, {@code oneOf}, {@code exact} (one of, untrimmed), {@code
 *       number}, or {@code date}
 *   <li>{@code values}, or {@code gte} and {@code lte}
 *   <li>{@code row}: whether an asset row must match it itself, or the study needs one entry that
 *       does
 * </ul>
 *
 * A range on two fields becomes two conditions, one for each bound. As row conditions both apply to
 * one entry; as study conditions each can match a different entry, as the two ES range clauses do
 * today (typed search assets registry, section 4).
 */
public record AssetFilterConditions(String json) {

  private static final String PREFIX = "study.assets.%s.";

  static final Set<AssetFilterKey> ACCESS_KEYS =
      Set.of(AssetFilterKey.MODEL_ACCESS, AssetFilterKey.WORKSPACE_ACCESS);

  static final Set<String> ACCESS_VALUES =
      Arrays.stream(AccessManagement.values())
          .map(AccessManagement::value)
          .collect(Collectors.toUnmodifiableSet());

  /**
   * The filters of the {@code datasets}, {@code studies}, and {@code counts} views: each keeps a
   * study that has one asset that matches, and two filters can match two different assets.
   */
  public static AssetFilterConditions studyFilters(List<AssetFilter> filters) {
    return of(filters, null);
  }

  /**
   * The filters of the {@code assets} view: those of the requested type must each match the row,
   * and those of another type are study filters.
   */
  public static AssetFilterConditions rowFilters(
      List<AssetFilter> filters, SearchAssetType resultType) {
    return of(filters, Objects.requireNonNull(resultType));
  }

  private static AssetFilterConditions of(List<AssetFilter> filters, SearchAssetType resultType) {
    // A repeated condition reads every row again and cannot change the result.
    Set<JsonObject> conditions = new LinkedHashSet<>();
    for (AssetFilter filter : filters) {
      AssetFilterKey key = filter.key();
      boolean row = key.rowFilterOf(resultType);
      switch (key.filterMatch().orElseThrow()) {
        case CONTAINS -> conditions.add(text(key, row, "contains", filter.values()));
        // An access value is read untrimmed, as the row reads it, so a filter never keeps a row
        // that shows no access value.
        case ONE_OF ->
            conditions.add(
                ACCESS_KEYS.contains(key)
                    ? text(key, row, "exact", accessValues(filter.values()))
                    : text(key, row, "oneOf", filter.values()));
        case RANGE -> addRange(conditions, key, row, filter.gte(), filter.lte());
        default -> throw new IllegalArgumentException("No asset match: " + key.key());
      }
    }
    JsonArray array = new JsonArray();
    conditions.forEach(array::add);
    return new AssetFilterConditions(array.toString());
  }

  /** A stored access value that is not one of the three is absent from the row, so none matches. */
  private static List<String> accessValues(List<String> values) {
    return values.stream().filter(ACCESS_VALUES::contains).toList();
  }

  private static JsonObject text(
      AssetFilterKey key, boolean row, String match, List<String> values) {
    JsonObject condition = condition(key, row, key.paths().getFirst(), match);
    JsonArray array = new JsonArray();
    values.forEach(array::add);
    condition.add("values", array);
    return condition;
  }

  private static void addRange(
      Collection<JsonObject> conditions, AssetFilterKey key, boolean row, String gte, String lte) {
    String match = key.type() == SearchValueType.DATE ? "date" : "number";
    String lower = key.path(SearchRangeBound.GTE);
    String upper = key.path(SearchRangeBound.LTE);
    if (lower.equals(upper)) {
      conditions.add(range(condition(key, row, lower, match), gte, lte));
      return;
    }
    if (gte != null) {
      conditions.add(range(condition(key, row, lower, match), gte, null));
    }
    if (lte != null) {
      conditions.add(range(condition(key, row, upper, match), null, lte));
    }
  }

  private static JsonObject range(JsonObject condition, String gte, String lte) {
    if (gte != null) {
      condition.addProperty("gte", gte);
    }
    if (lte != null) {
      condition.addProperty("lte", lte);
    }
    return condition;
  }

  private static JsonObject condition(AssetFilterKey key, boolean row, String path, String match) {
    JsonObject condition = new JsonObject();
    condition.addProperty("list", key.assetType().sourceList());
    condition.addProperty("path", jsonPath(key, path));
    condition.addProperty("match", match);
    condition.addProperty("row", row);
    return condition;
  }

  /** The JSON path of one field of the key in an entry of its asset list. */
  static String jsonPath(AssetFilterKey key, String path) {
    String field = path.substring(PREFIX.formatted(key.assetType().sourceList()).length());
    // Strict for a single value, so a stored array is not stepped into where the row reads nothing.
    StringBuilder jsonPath = new StringBuilder(key.list() ? "$" : "strict $");
    for (String name : field.split("\\.")) {
      jsonPath.append(".\"").append(name).append('"');
    }
    if (key.list()) {
      // Lax mode reads one stored text as a list of that text, as older registrations store it.
      jsonPath.append("[*]");
    }
    return jsonPath.toString();
  }
}
