package org.broadinstitute.consent.http.service.search;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The checked filters of one request on the dataset keys (docs/plans/typed-search-datasets-
 * registry.md, section 1). A null set or range means no filter on the key. Values of a key that
 * matches without regard to case are in lower case, as the search document stores them.
 *
 * <p>Two filters on one key both apply. For a key with one value the builder keeps the values
 * common to both, and for a range the tighter bounds. A key that holds a list keeps each filter, as
 * a row must have an element of each.
 */
public record DatasetFilters(
    Set<String> accessManagement,
    List<Set<String>> dataUse,
    List<Set<String>> dataUseModifiers,
    List<Set<String>> dataType,
    Set<String> dac,
    Range participantCount,
    Set<String> soApprovalModel,
    Set<Boolean> instantApproval) {

  public static final DatasetFilters NONE = builder().build();

  public DatasetFilters {
    dataUse = dataUse == null ? List.of() : List.copyOf(dataUse);
    dataUseModifiers = dataUseModifiers == null ? List.of() : List.copyOf(dataUseModifiers);
    dataType = dataType == null ? List.of() : List.copyOf(dataType);
  }

  /** A range with one or two inclusive bounds. A null bound is open. */
  public record Range(BigDecimal gte, BigDecimal lte) {}

  public static Builder builder() {
    return new Builder();
  }

  /** The keys that have a filter. */
  public Set<DatasetSearchKey> keys() {
    Set<DatasetSearchKey> keys = EnumSet.noneOf(DatasetSearchKey.class);
    addIf(keys, DatasetSearchKey.ACCESS_MANAGEMENT, accessManagement != null);
    addIf(keys, DatasetSearchKey.DATA_USE, !dataUse.isEmpty());
    addIf(keys, DatasetSearchKey.DATA_USE_MODIFIERS, !dataUseModifiers.isEmpty());
    addIf(keys, DatasetSearchKey.DATA_TYPE, !dataType.isEmpty());
    addIf(keys, DatasetSearchKey.DAC, dac != null);
    addIf(keys, DatasetSearchKey.PARTICIPANT_COUNT, participantCount != null);
    addIf(keys, DatasetSearchKey.SO_APPROVAL_MODEL, soApprovalModel != null);
    addIf(keys, DatasetSearchKey.INSTANT_APPROVAL, instantApproval != null);
    return keys;
  }

  private static void addIf(Set<DatasetSearchKey> keys, DatasetSearchKey key, boolean present) {
    if (present) {
      keys.add(key);
    }
  }

  /**
   * Checks each filter against the match and the value type that the registry gives its key (typed
   * search contract, section 4).
   */
  public static final class Builder {
    private static final int MAX_BOUND_DIGITS = 1000;

    private final Map<DatasetSearchKey, Set<Object>> values = new EnumMap<>(DatasetSearchKey.class);
    private final Map<DatasetSearchKey, List<Set<Object>>> lists =
        new EnumMap<>(DatasetSearchKey.class);
    private final Map<DatasetSearchKey, Range> ranges = new EnumMap<>(DatasetSearchKey.class);

    private Builder() {}

    /**
     * A filter that matches a row whose value, or one element of whose list, is one of the values.
     *
     * @throws DatasetFilterException for an empty list, a value of the wrong type, or a key that
     *     takes a range
     * @throws SearchFieldException for a key that permits no filter
     */
    public Builder values(DatasetSearchKey key, List<?> filterValues) {
      SearchFilterMatch match = filterMatch(key);
      if (match == SearchFilterMatch.RANGE) {
        throw DatasetFilterException.rangeOnly(key);
      }
      if (filterValues == null || filterValues.isEmpty()) {
        throw DatasetFilterException.emptyValues(key);
      }
      Set<Object> checked = new LinkedHashSet<>();
      for (Object value : filterValues) {
        checked.add(checked(key, match, value));
      }
      if (key.list()) {
        lists.computeIfAbsent(key, k -> new ArrayList<>()).add(checked);
      } else {
        values.merge(
            key,
            checked,
            (previous, next) -> {
              previous.removeIf(kept -> next.stream().noneMatch(value -> same(key, kept, value)));
              return previous;
            });
      }
      return this;
    }

    /**
     * A filter that matches a row whose value is in the range, bounds included. A row without a
     * value is in no range.
     *
     * @throws DatasetFilterException for a range without a bound, with {@code gte} greater than
     *     {@code lte}, or on a key that takes values
     * @throws SearchFieldException for a key that permits no filter
     */
    public Builder range(DatasetSearchKey key, BigDecimal gte, BigDecimal lte) {
      if (filterMatch(key) != SearchFilterMatch.RANGE) {
        throw DatasetFilterException.noRange(key);
      }
      if (gte == null && lte == null) {
        throw DatasetFilterException.emptyRange(key);
      }
      if (!readable(gte) || !readable(lte)) {
        throw DatasetFilterException.invalidBound(key);
      }
      if (gte != null && lte != null && gte.compareTo(lte) > 0) {
        throw DatasetFilterException.invertedRange(key);
      }
      Range previous = ranges.get(key);
      ranges.put(
          key,
          previous == null
              ? new Range(gte, lte)
              : new Range(bound(previous.gte(), gte, true), bound(previous.lte(), lte, false)));
      return this;
    }

    public DatasetFilters build() {
      return new DatasetFilters(
          text(DatasetSearchKey.ACCESS_MANAGEMENT),
          textLists(DatasetSearchKey.DATA_USE),
          textLists(DatasetSearchKey.DATA_USE_MODIFIERS),
          textLists(DatasetSearchKey.DATA_TYPE),
          text(DatasetSearchKey.DAC),
          ranges.get(DatasetSearchKey.PARTICIPANT_COUNT),
          text(DatasetSearchKey.SO_APPROVAL_MODEL),
          values.containsKey(DatasetSearchKey.INSTANT_APPROVAL)
              ? values.get(DatasetSearchKey.INSTANT_APPROVAL).stream()
                  .map(Boolean.class::cast)
                  .collect(Collectors.toUnmodifiableSet())
              : null);
    }

    private static SearchFilterMatch filterMatch(DatasetSearchKey key) {
      return key.filterMatch()
          .orElseThrow(() -> SearchFieldException.unknownKey(SearchOperation.FILTER, key.key()));
    }

    private static Object checked(DatasetSearchKey key, SearchFilterMatch match, Object value) {
      if (key.type() == SearchValueType.TEXT && value instanceof String text) {
        // PostgreSQL cannot store a NUL in text or jsonb, so the query would fail.
        if (text.indexOf('\0') >= 0) {
          throw DatasetFilterException.invalidText(key);
        }
        // The DAC name is lower-cased in SQL on both sides, so its value keeps its case here.
        return match == SearchFilterMatch.ONE_OF_IGNORE_CASE && key != DatasetSearchKey.DAC
            ? text.toLowerCase(Locale.ROOT)
            : text;
      }
      if (key.type() == SearchValueType.BOOLEAN && value instanceof Boolean bool) {
        return bool;
      }
      throw DatasetFilterException.wrongValueType(key);
    }

    // PostgreSQL's numeric refuses an exponent past 1000, so such a bound must be a 400, not a 500.
    private static boolean readable(BigDecimal bound) {
      return bound == null
          || ((long) bound.precision() - bound.scale() <= MAX_BOUND_DIGITS
              && bound.scale() <= MAX_BOUND_DIGITS);
    }

    private static boolean same(DatasetSearchKey key, Object kept, Object value) {
      return key == DatasetSearchKey.DAC
          ? ((String) kept).equalsIgnoreCase((String) value)
          : kept.equals(value);
    }

    private static BigDecimal bound(BigDecimal previous, BigDecimal next, boolean lower) {
      if (previous == null || next == null) {
        return previous == null ? next : previous;
      }
      return (previous.compareTo(next) > 0) == lower ? previous : next;
    }

    private Set<String> text(DatasetSearchKey key) {
      Set<Object> keyValues = values.get(key);
      return keyValues == null ? null : strings(keyValues);
    }

    private List<Set<String>> textLists(DatasetSearchKey key) {
      return lists.getOrDefault(key, List.of()).stream().map(Builder::strings).toList();
    }

    private static Set<String> strings(Set<Object> keyValues) {
      return keyValues.stream().map(String.class::cast).collect(Collectors.toUnmodifiableSet());
    }
  }
}
