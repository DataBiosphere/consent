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
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.Bound;

/**
 * Compares the two sides of a pair (design section 5.4) and checks the named rules of its {@code
 * changes} (section 8.1). A difference is an expected change only when, for each different id or
 * count, the check of one of the pair's rules holds. A rule that has no check here explains
 * nothing.
 */
public final class ParityComparison {

  static final long ES_HIT_CAP = 10_000;
  static final int ES_BUCKET_CAP = 10_000;

  /** The ES default precision threshold of a {@code cardinality} aggregation. */
  static final long CARDINALITY_THRESHOLD = 3_000;

  static final long CARDINALITY_PERCENT = 6;
  private static final String STUDY_ID_FIELD = "study.studyId";
  private static final String STUDIES = "studies";
  private static final String PROPOSED = "proposed";
  private static final String DECIDED = "decided";

  private ParityComparison() {}

  /**
   * @param pair The bound pair: its {@code typed} node and ES body hold the values of the
   *     environment, which the rule checks read
   * @param caller The synthetic caller of the typed side
   */
  public static PairResult compare(
      Bound pair, SearchCaller caller, SideResult es, SideResult typed, RuleContext ctx) {
    String id = pair.pair().id();
    if (!es.refused() && !typed.refused() && es.isEmpty() && typed.isEmpty()) {
      return new PairResult(id, PairStatus.EMPTY, null, List.of(), List.of(), null);
    }
    Set<ParityRule> rules = rules(pair.pair().node());
    String view = pair.typed().path("view").asText("datasets");
    if (typed.refused() || es.refused()) {
      if (typed.refused()
          && !es.refused()
          && rules.contains(ParityRule.REFUSED_404)
          && ctx.isNonPublicWithoutGrant(
              caller,
              view,
              pair.typed().path("projection").asText(null),
              pair.typed().path("scope"))) {
        return new PairResult(
            id,
            PairStatus.REFUSED,
            null,
            List.of(),
            List.of(ParityRule.REFUSED_404.ruleName()),
            changeStatus(pair.pair().node(), Set.of(ParityRule.REFUSED_404)));
      }
      return new PairResult(
          id, PairStatus.DIFFERENT, null, List.of(Difference.marker("refused")), List.of(), null);
    }
    List<Difference> differences = differences(pair, es, typed);
    if (differences.isEmpty()) {
      return new PairResult(id, PairStatus.SAME, null, List.of(), List.of(), null);
    }
    Explainer explainer = new Explainer(pair, caller, es, typed, ctx, rules, view);
    boolean explained = true;
    for (Difference difference : differences) {
      explained &= explainer.explains(difference);
    }
    List<String> used =
        rules.stream().filter(explainer.used::contains).map(ParityRule::ruleName).toList();
    if (!explained) {
      return new PairResult(id, PairStatus.DIFFERENT, null, differences, used, null);
    }
    return new PairResult(
        id,
        PairStatus.EXPECTED_CHANGE,
        null,
        differences,
        used,
        changeStatus(pair.pair().node(), explainer.used));
  }

  /**
   * {@code proposed} when one {@code changes} entry of a rule that explained a difference is
   * proposed, else {@code decided}.
   */
  private static String changeStatus(JsonNode node, Set<ParityRule> explaining) {
    for (JsonNode change : node.path("changes")) {
      if (change.hasNonNull("rule")
          && explaining.contains(ParityRule.fromName(change.get("rule").asText()))
          && PROPOSED.equals(change.path("status").asText())) {
        return PROPOSED;
      }
    }
    return DECIDED;
  }

  private static Set<ParityRule> rules(JsonNode node) {
    Set<ParityRule> rules = new LinkedHashSet<>();
    for (JsonNode change : node.path("changes")) {
      if (change.hasNonNull("rule")) {
        rules.add(ParityRule.fromName(change.get("rule").asText()));
      }
    }
    return rules;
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

  // ---- The rule checks ----

  /** Checks the rules of one pair against its differences, and records the rules that explained. */
  private static final class Explainer {
    private final Bound pair;
    private final SearchCaller caller;
    private final SideResult es;
    private final SideResult typed;
    private final RuleContext ctx;
    private final Set<ParityRule> rules;
    private final boolean studyIds;
    private final Set<ParityRule> used = new HashSet<>();
    private Set<ParityRule> idRules;

    Explainer(
        Bound pair,
        SearchCaller caller,
        SideResult es,
        SideResult typed,
        RuleContext ctx,
        Set<ParityRule> rules,
        String view) {
      this.pair = pair;
      this.caller = caller;
      this.es = es;
      this.typed = typed;
      this.ctx = ctx;
      this.rules = rules;
      this.studyIds = STUDIES.equals(view);
    }

    boolean explains(Difference d) {
      return switch (d.field()) {
        case "ids" -> explainsIds(d);
        case "total" -> explainsTotal(d);
        case "totals", "counts" -> explainsCount(d);
        default -> false;
      };
    }

    /** Each extra id must be removed by the check of a rule. */
    private boolean explainsIds(Difference d) {
      Set<ParityRule> explaining = explainIds(d);
      if (explaining == null) {
        return false;
      }
      used.addAll(explaining);
      return true;
    }

    /** The rules that explain every id of the difference, or null when one id stays unexplained. */
    private Set<ParityRule> explainIds(Difference d) {
      Set<String> esLeft = new LinkedHashSet<>(d.onlyEs());
      Set<String> typedLeft = new LinkedHashSet<>(d.onlyTyped());
      Set<ParityRule> explaining = new HashSet<>();
      for (ParityRule rule : rules) {
        Set<String> removed =
            switch (rule) {
              case NON_PUBLIC_GRANT ->
                  matching(
                      typedLeft, ids -> ctx.nonPublicStudiesWithGrant(caller, pair.typed(), ids));
              case CUSTODIAN_OWNER ->
                  matching(typedLeft, ids -> ctx.datasetsOfCustodianOrCreator(caller, ids));
              case ES_BUCKET_CAP -> bucketCapReached() ? Set.copyOf(typedLeft) : Set.of();
              default -> Set.of();
            };
        if (!removed.isEmpty()) {
          explaining.add(rule);
          esLeft.removeAll(removed);
          typedLeft.removeAll(removed);
        }
      }
      return esLeft.isEmpty() && typedLeft.isEmpty() ? explaining : null;
    }

    /**
     * The ids that a dataset check holds for. In the {@code studies} view an id is a study, which
     * holds when the check holds for one of its published datasets. An id that is not a number
     * never holds.
     */
    private Set<String> matching(
        Set<String> ids, Function<Collection<Integer>, Set<Integer>> datasetCheck) {
      Set<Integer> numbers = new HashSet<>();
      for (String id : ids) {
        try {
          numbers.add(Integer.valueOf(id));
        } catch (NumberFormatException e) {
          // Not a row id the rules can read.
        }
      }
      if (numbers.isEmpty()) {
        return Set.of();
      }
      Set<String> result = new HashSet<>();
      if (studyIds) {
        Map<Integer, Set<Integer>> datasets = ctx.publishedDatasetsOfStudies(numbers);
        Set<Integer> all = new HashSet<>();
        datasets.values().forEach(all::addAll);
        Set<Integer> passing = all.isEmpty() ? Set.of() : datasetCheck.apply(all);
        datasets.forEach(
            (study, ofStudy) -> {
              if (ofStudy.stream().anyMatch(passing::contains)) {
                result.add(String.valueOf(study));
              }
            });
      } else {
        datasetCheck.apply(numbers).forEach(n -> result.add(String.valueOf(n)));
      }
      result.retainAll(ids);
      return result;
    }

    /**
     * The hit cap or the cardinality of ES, or an ids difference that the rules explain on pages
     * that hold every row of both sides: then the totals differ by the explained ids alone.
     */
    private boolean explainsTotal(Difference d) {
      if (d.es() == null || d.typed() == null) {
        return false;
      }
      if (rules.contains(ParityRule.ES_HIT_CAP)
          && es.totalIsLowerBound()
          && d.es() == ES_HIT_CAP
          && d.typed() >= ES_HIT_CAP) {
        used.add(ParityRule.ES_HIT_CAP);
        return true;
      }
      if (rules.contains(ParityRule.ES_CARDINALITY)
          && studyIds
          && countsStudiesWithCardinality()
          && withinCardinalityPrecision(d.es(), d.typed())) {
        used.add(ParityRule.ES_CARDINALITY);
        return true;
      }
      if (es.ids().size() != es.total() || typed.ids().size() != typed.total()) {
        return false;
      }
      if (idRules == null) {
        Difference ids = idsDifference(es, typed);
        idRules = ids == null ? Set.of() : explainIds(ids);
      }
      if (idRules == null || idRules.isEmpty()) {
        return false;
      }
      used.addAll(idRules);
      return true;
    }

    /**
     * A total of the {@code counts} view, or a dashboard count. The cardinality of ES explains a
     * study count. No other rule explains a count: the data cannot tie it to the rows that another
     * rule names.
     */
    private boolean explainsCount(Difference d) {
      if (d.es() == null || d.typed() == null) {
        return false;
      }
      String name = d.key().substring(d.key().lastIndexOf('.') + 1);
      if (rules.contains(ParityRule.ES_CARDINALITY)
          && STUDIES.equals(name)
          && countsStudiesWithCardinality()
          && withinCardinalityPrecision(d.es(), d.typed())) {
        used.add(ParityRule.ES_CARDINALITY);
        return true;
      }
      return false;
    }

    /**
     * Whether ES read 10,000 study buckets, in the studies view, where each bucket is a row. ES
     * returns no study after the 10,000th, so then each study that only the typed side has is one.
     */
    private boolean bucketCapReached() {
      return studyIds && es.ids().size() == ES_BUCKET_CAP;
    }

    /** Whether the ES body counts studies with a {@code cardinality} aggregation. */
    private boolean countsStudiesWithCardinality() {
      return hasStudyCardinality(pair.esBody());
    }

    private static boolean hasStudyCardinality(JsonNode node) {
      if (node.has("cardinality")
          && STUDY_ID_FIELD.equals(node.get("cardinality").path("field").asText())) {
        return true;
      }
      for (JsonNode child : node) {
        if (child.isContainerNode() && hasStudyCardinality(child)) {
          return true;
        }
      }
      return false;
    }
  }

  /**
   * At or below the precision threshold, a cardinality count is exact, so the counts must be equal.
   * Above it, the difference must be at most 6% of the typed count.
   */
  static boolean withinCardinalityPrecision(long es, long typed) {
    if (typed <= CARDINALITY_THRESHOLD) {
      return es == typed;
    }
    return Math.abs(es - typed) * 100 <= CARDINALITY_PERCENT * typed;
  }
}
