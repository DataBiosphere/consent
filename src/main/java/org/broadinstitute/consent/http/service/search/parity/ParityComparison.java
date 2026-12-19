package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.Bound;

/**
 * Compares the two sides of a pair (design section 5.4). It checks none of the named rules of its
 * {@code changes} (section 8.1), so a pair whose sides differ is different.
 */
public final class ParityComparison {

  private ParityComparison() {}

  public static PairResult compare(Bound pair, SideResult es, SideResult typed) {
    String id = pair.pair().id();
    if (!es.refused() && !typed.refused() && es.isEmpty() && typed.isEmpty()) {
      return new PairResult(id, PairStatus.EMPTY, null, List.of(), List.of(), null);
    }
    if (typed.refused() || es.refused()) {
      return new PairResult(
          id, PairStatus.DIFFERENT, null, List.of(Difference.marker("refused")), List.of(), null);
    }
    List<Difference> differences = differences(pair, es, typed);
    if (differences.isEmpty()) {
      return new PairResult(id, PairStatus.SAME, null, List.of(), List.of(), null);
    }
    return new PairResult(id, PairStatus.DIFFERENT, null, differences, List.of(), null);
  }

  // ---- The comparison ----

  private static List<Difference> differences(Bound pair, SideResult es, SideResult typed) {
    Set<String> compare = new HashSet<>();
    pair.pair().node().path("compare").forEach(f -> compare.add(f.asText()));
    List<Difference> differences = new ArrayList<>();
    if (compare.contains("ids")) {
      Difference ids = idsDifference(es, typed);
      if (ids != null) {
        differences.add(ids);
      }
    }
    if (compare.contains("order")
        && !sharedOrder(es.ids(), typed.ids()).equals(sharedOrder(typed.ids(), es.ids()))) {
      differences.add(Difference.marker("order"));
    }
    if (compare.contains("total") && !Objects.equals(es.total(), typed.total())) {
      differences.add(Difference.number("total", es.total(), typed.total(), null));
    }
    if (compare.contains("facets")) {
      boolean options = pair.pair().node().path("browser").path("options").asBoolean(false);
      for (String key : facetKeys(pair.typed(), typed)) {
        addFacetDifferences(
            differences,
            key,
            es.facets().getOrDefault(key, Map.of()),
            typed.facets().getOrDefault(key, Map.of()),
            options);
      }
    }
    for (String field : List.of("totals", "counts")) {
      if (compare.contains(field)) {
        Set<String> keys = new TreeSet<>(es.counts().keySet());
        keys.addAll(typed.counts().keySet());
        for (String key : keys) {
          Long e = es.counts().get(key);
          Long t = typed.counts().get(key);
          if (!Objects.equals(e, t)) {
            differences.add(Difference.number(field, e, t, key));
          }
        }
      }
    }
    return differences;
  }

  /** The ids difference, or null when both sides hold the same set. */
  private static Difference idsDifference(SideResult es, SideResult typed) {
    Set<String> esIds = new HashSet<>(es.ids());
    Set<String> typedIds = new HashSet<>(typed.ids());
    List<String> onlyEs = es.ids().stream().filter(i -> !typedIds.contains(i)).distinct().toList();
    List<String> onlyTyped =
        typed.ids().stream().filter(i -> !esIds.contains(i)).distinct().toList();
    return onlyEs.isEmpty() && onlyTyped.isEmpty() ? null : Difference.ids(onlyEs, onlyTyped);
  }

  /** The ids of one side that the other side also has, in order: an extra id is no order change. */
  private static List<String> sharedOrder(List<String> ids, List<String> other) {
    Set<String> shared = new HashSet<>(other);
    return ids.stream().filter(shared::contains).toList();
  }

  /** The facet keys of the typed request, or of the typed side when the request names none. */
  private static Collection<String> facetKeys(JsonNode typedRequest, SideResult typed) {
    Set<String> keys = new LinkedHashSet<>();
    typedRequest.path("facets").forEach(f -> keys.add(f.path("key").asText()));
    return keys.isEmpty() ? typed.facets().keySet() : keys;
  }

  private static void addFacetDifferences(
      List<Difference> differences,
      String key,
      Map<String, Long> es,
      Map<String, Long> typed,
      boolean options) {
    Function<String, String> shown = v -> ReportValues.facetValue(key, v);
    List<String> onlyEs =
        es.keySet().stream().filter(v -> !typed.containsKey(v)).sorted().map(shown).toList();
    List<String> onlyTyped =
        typed.keySet().stream().filter(v -> !es.containsKey(v)).sorted().map(shown).toList();
    if (!onlyEs.isEmpty() || !onlyTyped.isEmpty()) {
      differences.add(new Difference("facets", onlyEs, onlyTyped, null, null, key));
    }
    if (options) {
      return;
    }
    es.keySet().stream()
        .filter(typed::containsKey)
        .filter(v -> !es.get(v).equals(typed.get(v)))
        .sorted()
        .forEach(
            v ->
                differences.add(
                    Difference.number(
                        "facets", es.get(v), typed.get(v), key + "/" + shown.apply(v))));
  }
}
