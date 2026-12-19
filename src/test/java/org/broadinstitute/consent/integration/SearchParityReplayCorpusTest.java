package org.broadinstitute.consent.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.configurations.ElasticSearchConfiguration;
import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.TestingDAO;
import org.broadinstitute.consent.http.matching.TranslationUtil;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusCore;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusLoader;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusLoader.LoadedCorpus;
import org.broadinstitute.consent.http.service.ElasticSearchDashboardSearchService;
import org.broadinstitute.consent.http.service.ElasticSearchService;
import org.broadinstitute.consent.http.service.ElasticSearchService.Reindex;
import org.broadinstitute.consent.http.service.OntologyService;
import org.broadinstitute.consent.http.service.PostgresDashboardSearchService;
import org.broadinstitute.consent.http.service.SearchParityReplayService;
import org.broadinstitute.consent.http.service.TypedDatasetFilterService;
import org.broadinstitute.consent.http.service.TypedDatasetService;
import org.broadinstitute.consent.http.service.TypedSearchAuthorizationService;
import org.broadinstitute.consent.http.service.TypedSearchQueries;
import org.broadinstitute.consent.http.service.TypedSearchService;
import org.broadinstitute.consent.http.service.TypedSearchTextService;
import org.broadinstitute.consent.http.service.VisibleDatasetService;
import org.broadinstitute.consent.http.service.dao.DatasetPublication;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.broadinstitute.consent.http.service.search.parity.Difference;
import org.broadinstitute.consent.http.service.search.parity.PairResult;
import org.broadinstitute.consent.http.service.search.parity.PairStatus;
import org.broadinstitute.consent.http.service.search.parity.ParityBindings;
import org.broadinstitute.consent.http.service.search.parity.ParityRule;
import org.broadinstitute.consent.http.service.search.parity.ParityRuleService;
import org.broadinstitute.consent.http.service.search.parity.ReplayReport;
import org.broadinstitute.consent.http.service.search.parity.ReplayRequest;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog.Pair;
import org.elasticsearch.client.Request;
import org.elasticsearch.client.ResponseException;
import org.jdbi.v3.core.Jdbi;
import org.junit.jupiter.api.Test;

/**
 * Replays the search pair catalog against the synthetic search corpus, loaded into the PostgreSQL
 * test database and indexed into the Elasticsearch test cluster (design section 6 of
 * docs/plans/search-parity-replay-design.md). The fixture {@link SearchParityCorpusFixture} maps
 * each catalog value to a corpus key.
 */
class SearchParityReplayCorpusTest extends ElasticSearchContainerTests {

  /** The bulk request of ElasticSearchService names the index {@code dataset}, as in prod. */
  private static final String INDEX = "dataset";

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final SearchCorpus CORPUS = SearchCorpusCore.build();

  /** The statuses that fail the replay (design section 6). */
  private static final Set<PairStatus> FAILING =
      Set.of(PairStatus.DIFFERENT, PairStatus.EMPTY, PairStatus.ERROR, PairStatus.NOT_BOUND);

  /** The statuses of a compared pair: refused passes only with its refused-404 entry. */
  private static final Set<PairStatus> COMPARED =
      Set.of(PairStatus.SAME, PairStatus.EXPECTED_CHANGE, PairStatus.REFUSED);

  /** The pairs that the corpus row study-in-custody turns into an expected change. */
  private static final List<String> CUSTODIAN_PAIRS =
      List.of("submissions.json/datasets", "dashboards.json/data-submissions");

  /**
   * The search text pairs that show a limit of the PostgreSQL text index, with the side that alone
   * finds the one dataset of the pair. No rule explains them yet: the field length measurement of
   * PR #3562 decides between a fix and an accepted change. Until then each must keep this shape.
   */
  private static final Map<String, TextLimit> TEXT_LIMIT_PAIRS =
      Map.of(
          "datasets-tab.json/search-text-long-value",
          new TextLimit(true, SearchCorpusCore.STUDY_LONG_VALUE),
          "datasets-tab.json/search-text-repeated-word",
          new TextLimit(true, SearchCorpusCore.STUDY_REPEATED_WORD),
          "datasets-tab.json/search-text-long-word",
          new TextLimit(false, SearchCorpusCore.STUDY_LONG_WORD),
          "datasets-tab.json/search-text-scientific-notation",
          new TextLimit(false, SearchCorpusCore.STUDY_SCIENTIFIC_NOTATION));

  /**
   * @param esAlone Whether ES alone finds the dataset, or the typed search alone
   * @param study The corpus study whose one dataset the pair finds
   */
  private record TextLimit(boolean esAlone, String study) {}

  /** The replay, and the corpus that it ran on. */
  private record Replay(ReplayReport report, LoadedCorpus loaded) {}

  /** The views that the typed search does not serve yet, which give not-available. */
  private static final Set<String> LATER_VIEWS = Set.of("studies", "counts");

  /** The pairs, as file/id, that compare today: same, expected-change or refused. */
  private static final Set<String> COMPARED_PAIRS =
      Set.of(
          "dashboards.json/data-library-researcher",
          "dashboards.json/data-library-admin",
          "dashboards.json/data-submissions",
          "dashboards.json/dac-chair",
          "dashboards.json/dac-chair-without-dacs",
          "dashboards.json/dac-member",
          "dashboards.json/institution-library",
          "datasets-tab.json/sort-dataset-name",
          "datasets-tab.json/sort-study-name-list-facets",
          "datasets-tab.json/sort-access-management-admin",
          "datasets-tab.json/sort-dac-branded",
          "datasets-tab.json/sort-dataset-identifier-my-institution",
          "datasets-tab.json/sort-participant-count-instant-approval",
          "datasets-tab.json/instant-approval-false",
          "datasets-tab.json/cross-asset-filters",
          "datasets-tab.json/signing-official",
          "datasets-tab.json/facet-metadata",
          "datasets-tab.json/search-identifier",
          "datasets-tab.json/search-text-accent-plain",
          "datasets-tab.json/search-text-accent-accented",
          "study-page.json/grid",
          "study-page.json/header",
          "study-page.json/selectable-datasets",
          "study-page.json/dac-ids",
          "submissions.json/datasets",
          "submissions.json/chair-datasets",
          "v1-callers.json/dac-datasets-chair",
          "v1-callers.json/dac-datasets-chair-and-member",
          "v1-callers.json/manage-dac",
          "v1-callers.json/manage-dac-admin",
          "v1-callers.json/dataset-page-identifier",
          "v1-callers.json/dataset-page-identifier-lower-case",
          "v1-callers.json/dataset-page-id",
          "v1-callers.json/dar-review",
          "v1-callers.json/dar-review-member",
          "v1-callers.json/dar-review-chair");

  /**
   * Exists only to read the static {@code jdbi} that DAOTestHelper's listener starts for the test
   * run, since this class already extends ElasticSearchContainerTests.
   */
  private static final class Database extends DAOTestHelper {
    static Jdbi jdbi() {
      return jdbi;
    }
  }

  @Test
  void replayHasNoUnexplainedDifference() throws Exception {
    Jdbi jdbi = Database.jdbi();
    TestingDAO testingDAO = jdbi.onDemand(TestingDAO.class);
    testingDAO.truncateAllTables();
    int lastDictionaryKey =
        jdbi.withHandle(
            h ->
                h.createQuery("SELECT COALESCE(MAX(key_id), 0) FROM dictionary")
                    .mapTo(Integer.class)
                    .one());
    Throwable failure = null;
    try {
      Replay replay = replay(jdbi, SearchParityCorpusFixture.read());
      print(replay.report());
      assertReplayPasses(replay.report(), replay.loaded());
    } catch (Throwable t) {
      failure = t;
      throw t;
    } finally {
      try {
        try {
          // As SearchCorpusLoaderTest: the truncate keeps the dictionary, so remove the keys a
          // load adds.
          jdbi.useHandle(
              h -> {
                h.execute("TRUNCATE dataset_property");
                h.execute("DELETE FROM dictionary WHERE key_id > ?", lastDictionaryKey);
              });
          testingDAO.truncateAllTables();
        } finally {
          deleteIndex();
        }
      } catch (Exception cleanup) {
        // A failed cleanup does not hide the failure of the replay.
        if (failure == null) {
          throw cleanup;
        }
        failure.addSuppressed(cleanup);
      }
    }
  }

  private static void deleteIndex() throws Exception {
    try {
      statusOf(new Request("DELETE", "/" + INDEX));
    } catch (ResponseException e) {
      // A 404: the index was never created, as the replay failed before it.
      if (e.getResponse().getStatusLine().getStatusCode() != 404) {
        throw e;
      }
    }
  }

  private static String institutionName() {
    return SearchParityCorpusFixture.institutionName(CORPUS);
  }

  private static Replay replay(Jdbi jdbi, SearchParityCorpusFixture fixture) throws Exception {
    LoadedCorpus loaded = jdbi.withHandle(h -> SearchCorpusLoader.load(h, CORPUS));
    Set<Integer> published =
        CORPUS.aliasesWithIndexedDate().stream()
            .map(loaded.datasetIds()::get)
            .collect(Collectors.toSet());
    // The typed search reads the search rows, which the loader does not write.
    jdbi.useTransaction(h -> DatasetPublication.refresh(h, published));

    VisibleDatasetService visible = new VisibleDatasetService(jdbi);
    ElasticSearchService es = elasticSearch(jdbi);
    recreateIndex(INDEX, "{\"settings\":{\"number_of_shards\":1,\"number_of_replicas\":0}}");
    Reindex reindex = es.reindexIndexedDatasets(published);
    assertEquals(published, reindex.sent());
    assertEquals(Set.of(), reindex.failed());
    jsonResponse(new Request("POST", "/" + INDEX + "/_refresh"));

    TypedSearchService typed =
        new TypedSearchService(
            new TypedSearchAuthorizationService(visible),
            new TypedDatasetService(
                jdbi,
                visible,
                new TypedDatasetFilterService(jdbi),
                new TypedSearchTextService(jdbi, new TypedSearchConfiguration())),
            new TypedSearchQueries(jdbi, Duration.ofSeconds(30)),
            new TypedSearchConfiguration());
    SearchParityReplayService service =
        new SearchParityReplayService(
            es,
            typed,
            ElasticSearchDashboardSearchService.rejectingPartialResults(es),
            new PostgresDashboardSearchService(jdbi, visible),
            new ParityRuleService(jdbi, visible));

    Map<String, String> emails =
        CORPUS.users().stream().collect(Collectors.toMap(UserRow::key, UserRow::email));
    Map<Integer, String> identifiers =
        CORPUS.datasets().stream()
            .collect(Collectors.toMap(DatasetRow::alias, DatasetRow::identifier));
    ParityBindings bindings =
        fixture.bindings(
            required(loaded.userIds()),
            required(emails),
            required(loaded.dacIds()),
            key -> {
              if (!institutionName().equals(key)) {
                throw new IllegalArgumentException("The corpus has no institution " + key);
              }
              return loaded.institutionId();
            },
            required(loaded.datasetIds()),
            required(identifiers),
            required(loaded.studyIds()));
    return new Replay(service.replay(new ReplayRequest(List.of(), bindings), true), loaded);
  }

  private static <K, V> Function<K, V> required(Map<K, V> values) {
    return key -> {
      V value = values.get(key);
      if (value == null) {
        throw new IllegalArgumentException("The corpus has no row " + key);
      }
      return value;
    };
  }

  private static ElasticSearchService elasticSearch(Jdbi jdbi) {
    TranslationUtil translation = new TranslationUtil(jdbi);
    // The client carries the connection; the service reads only the index name and the switches.
    ElasticSearchConfiguration configuration = new ElasticSearchConfiguration();
    configuration.setDatasetIndexName(INDEX);
    return new ElasticSearchService(
        jdbi,
        new DatasetServiceDAO(jdbi, true),
        restClient(),
        configuration,
        new OntologyService(jdbi, null, null, translation),
        new AssetDataUse(translation),
        true);
  }

  /** The summary, then the status of each pair, for the pull request (design section 6). */
  private static void print(ReplayReport report) {
    StringBuilder out = new StringBuilder("Search parity replay against the corpus\n");
    report
        .summary()
        .forEach(
            (status, count) -> out.append(status.value()).append(": ").append(count).append('\n'));
    for (PairResult pair : report.pairs()) {
      out.append(pair.id()).append(' ').append(pair.status().value());
      if (pair.reason() != null) {
        out.append(" (").append(pair.reason()).append(')');
      }
      if (!pair.rules().isEmpty()) {
        out.append(' ').append(pair.rules());
      }
      if (!pair.differences().isEmpty()) {
        out.append(' ').append(pair.differences());
      }
      out.append('\n');
    }
    System.out.print(out);
  }

  private static void assertReplayPasses(ReplayReport report, LoadedCorpus loaded)
      throws IOException {
    // Pair ids repeat across files, so a result finds its pair by its position in catalog order.
    List<Pair> pairs = SearchPairCatalog.pairs();
    assertEquals(pairs.size(), report.pairs().size());

    List<String> failing = new ArrayList<>();
    List<String> unexplained = new ArrayList<>();
    Set<String> compared = new TreeSet<>();
    Map<String, PairResult> results = new HashMap<>();
    for (int i = 0; i < pairs.size(); i++) {
      Pair pair = pairs.get(i);
      PairResult result = report.pairs().get(i);
      assertEquals(pair.id(), result.id());
      results.put(key(pair), result);
      if (TEXT_LIMIT_PAIRS.containsKey(key(pair))) {
        assertTextLimit(key(pair), result, loaded);
        continue;
      }
      // A compared pair that declares refused-404 must be refused, and only such a pair may be.
      boolean refusalMismatch =
          COMPARED.contains(result.status())
              && (result.status() == PairStatus.REFUSED) != expectsRefusal(pair);
      if (FAILING.contains(result.status()) || refusalMismatch) {
        failing.add(key(pair) + " " + result.status().value());
      }
      if (result.status() == PairStatus.NOT_AVAILABLE && !servedLater(pair)) {
        unexplained.add(key(pair));
      }
      if (COMPARED.contains(result.status())) {
        compared.add(key(pair));
      }
    }
    assertEquals(List.of(), failing);
    // A pinned pair that leaves the catalog must leave this list too.
    assertEquals(
        Set.of(),
        TEXT_LIMIT_PAIRS.keySet().stream()
            .filter(pair -> !results.containsKey(pair))
            .collect(Collectors.toSet()),
        "text-limit pairs missing from the report");
    // The custodian of a study that the caller did not create: the ES ownership clause misses it.
    for (String custodianPair : CUSTODIAN_PAIRS) {
      PairResult result = results.get(custodianPair);
      assertEquals(PairStatus.EXPECTED_CHANGE, result.status(), custodianPair);
      assertEquals(List.of(ParityRule.CUSTODIAN_OWNER.ruleName()), result.rules(), custodianPair);
    }
    assertEquals(List.of(), unexplained, "not-available without a browser step or a later view");

    // Pinned, so that a pair that falls to not-available, or one that starts to compare, shows.
    Set<String> added = new TreeSet<>(compared);
    added.removeAll(COMPARED_PAIRS);
    Set<String> removed = new TreeSet<>(COMPARED_PAIRS);
    removed.removeAll(compared);
    assertTrue(
        added.isEmpty() && removed.isEmpty(),
        "The compared pairs changed. Added: %s. Removed: %s".formatted(added, removed));
  }

  private static String key(Pair pair) {
    return pair.file() + "/" + pair.id();
  }

  /**
   * Whether the server does not serve the pair yet: a pair with a {@code browser} step, a view
   * other than {@code datasets} (the studies and counts views).
   */
  private static boolean servedLater(Pair pair) {
    if (pair.node().has("browser")) {
      return true;
    }
    JsonNode typed = pair.typed();
    if (typed == null) {
      return false;
    }
    return LATER_VIEWS.contains(typed.path("view").asText());
  }

  private static void assertTextLimit(String pair, PairResult result, LoadedCorpus loaded) {
    TextLimit limit = TEXT_LIMIT_PAIRS.get(pair);
    List<Integer> aliases =
        CORPUS.datasets().stream()
            .filter(d -> limit.study().equals(d.studyKey()))
            .map(DatasetRow::alias)
            .toList();
    assertEquals(1, aliases.size(), pair);
    List<String> expected = List.of(String.valueOf(loaded.datasetIds().get(aliases.get(0))));

    assertEquals(PairStatus.DIFFERENT, result.status(), pair);
    assertEquals(1, result.differences().size(), pair);
    Difference difference = result.differences().get(0);
    assertEquals("ids", difference.field(), pair);
    assertEquals(expected, limit.esAlone() ? difference.onlyEs() : difference.onlyTyped(), pair);
    assertEquals(List.of(), limit.esAlone() ? difference.onlyTyped() : difference.onlyEs(), pair);
  }

  private static boolean expectsRefusal(Pair pair) {
    for (JsonNode change : pair.node().path("changes")) {
      if (ParityRule.REFUSED_404.ruleName().equals(change.path("rule").asText())) {
        return true;
      }
    }
    return false;
  }
}
