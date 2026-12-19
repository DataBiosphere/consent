package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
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

  /** The rules whose condition holds for each extra row, so that they can explain its counts. */
  private static final List<ParityRule> ROW_RULES =
      List.of(ParityRule.NON_PUBLIC_GRANT, ParityRule.CUSTODIAN_OWNER);

  private static final String SUBMISSION_COUNT = "getDataSubmissionCount";

  /** The name of a dashboard value that is one number ({@link SideResult#dashboard}). */
  private static final String SUBMISSION_COUNT_FIELD = "count";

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

    /** The single-valued check of each facet key and number of extra rows, made once. */
    private final Map<String, Boolean> singleValuedWithin = new HashMap<>();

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
        case "facets" -> explainsFacet(d);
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
              case WHOLE_VALUE_FILTER -> matching(esLeft, this::matchingOnlyAsWords);
              case PARTIAL_ASSET_FILTER -> matching(typedLeft, this::matchingAssetValuePartly);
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

    private Set<Integer> matchingOnlyAsWords(Collection<Integer> datasetIds) {
      Set<Integer> result = new HashSet<>();
      for (JsonNode filter : pair.typed().path("filters")) {
        if (filter.path("values").isArray()) {
          List<String> values = new ArrayList<>();
          filter.get("values").forEach(v -> values.add(v.asText()));
          result.addAll(
              ctx.datasetsMatchingOnlyAsWords(filter.path("key").asText(), values, datasetIds));
        }
      }
      return result;
    }

    private Set<Integer> matchingAssetValuePartly(Collection<Integer> datasetIds) {
      Set<Integer> result = new HashSet<>();
      for (JsonNode filter : pair.typed().path("filters")) {
        if (filter.path("values").isArray()) {
          result.addAll(ctx.datasetsMatchingAssetValuePartly(filter, datasetIds));
        }
      }
      return result;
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
     * A facet difference, by a rule that explains each extra row: {@code non-public-grant} or
     * {@code custodian-owner} (design section 8.1, "each count difference comes from such rows").
     * The rule must explain every id that only the typed side has, alone, on pages that hold every
     * row of both sides, with no id that only ES has; those rows are E. Then each bucket that
     * differs must have a typed count at least the ES count and at most |E| above it, a bucket that
     * only the typed side has counting as 0 on the ES side. For a key that is not a list ({@link
     * DatasetSearchKey#list()} false, or a key that is not a dataset key), each row is in one
     * bucket, so the sum of those differences over all buckets of the key must also be at most |E|.
     * The replay does not read the facet values of the rows of E, so this is a bound, not an exact
     * account. A bucket that only ES has, or with more on the ES side, is never explained.
     */
    private boolean explainsFacet(Difference d) {
      for (ParityRule rule : ROW_RULES) {
        if (!rules.contains(rule)) {
          continue;
        }
        int extra = extraRowsOf(rule);
        if (extra > 0 && facetWithin(d, extra)) {
          used.add(rule);
          return true;
        }
      }
      return false;
    }

    private boolean facetWithin(Difference d, int extra) {
      if (d.key() == null) {
        return false;
      }
      if (d.es() != null && d.typed() != null) {
        if (d.typed() < d.es() || d.typed() - d.es() > extra) {
          return false;
        }
      } else {
        if (!d.onlyEs().isEmpty()) {
          return false;
        }
        Map<String, Long> esBuckets = es.facets().getOrDefault(d.key(), Map.of());
        boolean each =
            typed.facets().getOrDefault(d.key(), Map.of()).entrySet().stream()
                .filter(b -> !esBuckets.containsKey(b.getKey()))
                .allMatch(b -> b.getValue() <= extra);
        if (!each) {
          return false;
        }
      }
      String key = facetKey(d);
      return isListKey(key)
          || singleValuedWithin.computeIfAbsent(key + "/" + extra, k -> keyWithin(key, extra));
    }

    /** The facet key of a facet difference: a count difference has the key "facet/value". */
    private static String facetKey(Difference d) {
      int slash = d.key().indexOf('/');
      return slash < 0 ? d.key() : d.key().substring(0, slash);
    }

    private static boolean isListKey(String key) {
      return Arrays.stream(DatasetSearchKey.values())
          .anyMatch(k -> k.key().equals(key) && k.list());
    }

    /**
     * Over all facet differences of a key whose rows are each in one bucket: no bucket has more on
     * the ES side or exists only on the ES side, and the typed side has at most {@code extra} more
     * in all. Buckets whose counts the pair does not compare (browser options) are not differences.
     */
    private boolean keyWithin(String key, int extra) {
      Map<String, Long> esBuckets = es.facets().getOrDefault(key, Map.of());
      Map<String, Long> typedBuckets = typed.facets().getOrDefault(key, Map.of());
      boolean options = pair.pair().node().path("browser").path("options").asBoolean(false);
      long sum = 0;
      for (Map.Entry<String, Long> bucket : esBuckets.entrySet()) {
        Long t = typedBuckets.get(bucket.getKey());
        if (t == null) {
          return false;
        }
        if (!options) {
          if (bucket.getValue() > t) {
            return false;
          }
          sum += t - bucket.getValue();
        }
      }
      for (Map.Entry<String, Long> bucket : typedBuckets.entrySet()) {
        if (!esBuckets.containsKey(bucket.getKey())) {
          sum += bucket.getValue();
        }
      }
      return sum <= extra;
    }

    /**
     * The number of rows that only the typed side has when the rule alone explains each of them, on
     * pages that hold every row of both sides, and ES has no row of its own; else 0.
     */
    private int extraRowsOf(ParityRule rule) {
      if (es.total() == null
          || typed.total() == null
          || es.ids().size() != es.total()
          || typed.ids().size() != typed.total()) {
        return 0;
      }
      Difference ids = idsDifference(es, typed);
      if (ids == null || !ids.onlyEs().isEmpty()) {
        return 0;
      }
      Set<String> extra = new LinkedHashSet<>(ids.onlyTyped());
      Set<String> accepted =
          switch (rule) {
            case NON_PUBLIC_GRANT ->
                matching(extra, i -> ctx.nonPublicStudiesWithGrant(caller, pair.typed(), i));
            case CUSTODIAN_OWNER ->
                matching(extra, i -> ctx.datasetsOfCustodianOrCreator(caller, i));
            default -> Set.of();
          };
      return accepted.containsAll(extra) ? extra.size() : 0;
    }

    /**
     * A total of the {@code counts} view, or a dashboard count. The cardinality of ES explains a
     * study count. {@code custodian-owner} explains the count of My Data Submissions (the {@code
     * getDataSubmissionCount} dashboard method) when the typed count is above the ES count by
     * exactly the part of it that the caller's rows kept only as a data custodian give: the rows
     * that the ES ownership clause, by creator and study submitter ids, does not find. No other
     * rule explains a count: the data cannot tie it to the rows that another rule names.
     */
    private boolean explainsCount(Difference d) {
      if (d.es() == null || d.typed() == null) {
        return false;
      }
      if (rules.contains(ParityRule.CUSTODIAN_OWNER)
          && SUBMISSION_COUNT.equals(pair.typed().path("method").asText())
          && SUBMISSION_COUNT_FIELD.equals(d.key())
          && d.typed() > d.es()
          && d.typed() - d.es() == ctx.submissionTotalOnlyAsCustodian(caller)) {
        used.add(ParityRule.CUSTODIAN_OWNER);
        return true;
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
