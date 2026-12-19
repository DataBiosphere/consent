package org.broadinstitute.consent.http.service.search.parity;

import java.lang.reflect.RecordComponent;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What one side of a parity pair returned, in the shape both sides are compared in.
 *
 * @param ids Row ids in result order
 * @param total The reported total, or null when the side reports none
 * @param facets Bucket counts by facet key and value
 * @param counts Named totals of the {@code counts} view or of a dashboard
 * @param refused True for a typed side that the service refused
 * @param totalIsLowerBound True when the total is a lower bound: ES reports {@code relation: gte}
 *     after it stops at its hit cap. An ES total of exactly 10,000 has {@code relation: eq}.
 */
public record SideResult(
    List<String> ids,
    Long total,
    Map<String, Map<String, Long>> facets,
    Map<String, Long> counts,
    boolean refused,
    boolean totalIsLowerBound) {

  /** A side whose total, if any, is exact. */
  public SideResult(
      List<String> ids,
      Long total,
      Map<String, Map<String, Long>> facets,
      Map<String, Long> counts,
      boolean refused) {
    this(ids, total, facets, counts, refused, false);
  }

  /** A typed side that the service refused. */
  public static SideResult ofRefused() {
    return new SideResult(List.of(), null, Map.of(), Map.of(), true);
  }

  public boolean isEmpty() {
    return ids.isEmpty()
        && (total == null || total == 0)
        && facets.values().stream().allMatch(Map::isEmpty)
        && counts.values().stream().allMatch(c -> c == 0);
  }

  /**
   * Flattens a dashboard value. A {@code long} is {@code count}; a record gives one count for each
   * component, a nested record under {@code component.name}. A record that is not nested inside
   * another is named by its type unless it is the {@code DacSearchCounts} wrapper.
   */
  static SideResult dashboard(Object value) {
    Map<String, Long> counts = new LinkedHashMap<>();
    if (value instanceof Long l) {
      counts.put("count", l);
    } else if (value.getClass().isRecord()) {
      String type = value.getClass().getSimpleName();
      String prefix =
          type.equals("DacSearchCounts")
              ? ""
              : Character.toLowerCase(type.charAt(0)) + type.substring(1);
      flatten(prefix, value, counts);
    } else {
      throw new IllegalArgumentException("Not a dashboard value: " + value.getClass().getName());
    }
    return new SideResult(List.of(), null, Map.of(), counts, false);
  }

  private static void flatten(String prefix, Object record, Map<String, Long> out) {
    try {
      for (RecordComponent c : record.getClass().getRecordComponents()) {
        Object v = c.getAccessor().invoke(record);
        String name = prefix.isEmpty() ? c.getName() : prefix + "." + c.getName();
        if (v instanceof Number n) {
          out.put(name, n.longValue());
        } else if (v != null && v.getClass().isRecord()) {
          flatten(name, v, out);
        }
      }
    } catch (ReflectiveOperationException e) {
      throw new IllegalStateException(e);
    }
  }
}
