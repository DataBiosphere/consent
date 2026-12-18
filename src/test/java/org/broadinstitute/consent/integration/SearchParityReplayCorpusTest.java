package org.broadinstitute.consent.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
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
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.StudyRow;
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
import org.broadinstitute.consent.http.service.VisibleDatasetService;
import org.broadinstitute.consent.http.service.dao.DatasetPublication;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.NotBound;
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
 * docs/plans/search-parity-replay-design.md). The fixture {@value #FIXTURE} maps each catalog value
 * to a corpus key.
 */
class SearchParityReplayCorpusTest extends ElasticSearchContainerTests {

  private static final String FIXTURE = "/fixtures/search-pairs-corpus.json";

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

  /** The fixture: for each kind of binding, each catalog value and its corpus key. */
  private record Fixture(
      Map<String, String> userIds,
      Map<String, String> emails,
      Map<String, String> dacIds,
      Map<String, String> institutionIds,
      Map<String, Integer> datasetIds,
      Map<String, Integer> datasetIdentifiers,
      Map<String, String> studyIds) {

    static Fixture read() throws IOException {
      try (InputStream in = SearchParityReplayCorpusTest.class.getResourceAsStream(FIXTURE)) {
        return MAPPER.readValue(in, Fixture.class);
      }
    }

    /** The bindings, with each corpus key replaced by the value that {@code value} gives it. */
    ParityBindings bindings(
        Function<String, Integer> userId,
        Function<String, String> email,
        Function<String, Integer> dacId,
        Function<String, Integer> institutionId,
        Function<Integer, Integer> datasetId,
        Function<Integer, String> identifier,
        Function<String, Integer> studyId) {
      return new ParityBindings(
          map(userIds, userId),
          map(emails, email),
          map(dacIds, dacId),
          map(institutionIds, institutionId),
          map(datasetIds, datasetId),
          map(datasetIdentifiers, identifier),
          map(studyIds, studyId));
    }

    private static <K, V> Map<String, V> map(Map<String, K> keys, Function<K, V> value) {
      Map<String, V> values = new HashMap<>();
      keys.forEach((catalogValue, corpusKey) -> values.put(catalogValue, value.apply(corpusKey)));
      return values;
    }
  }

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
  void everyCatalogValueHasACorpusKey() throws IOException {
    Fixture fixture = Fixture.read();
    // A distinct stand-in value for each corpus key, so that no database is needed.
    Map<Object, Integer> standIns = new HashMap<>();
    Function<Object, Integer> standIn = key -> standIns.computeIfAbsent(key, k -> standIns.size());
    ParityBindings bindings =
        fixture.bindings(
            standIn::apply,
            key -> "stand-in-" + standIn.apply(key),
            standIn::apply,
            standIn::apply,
            standIn::apply,
            alias -> "stand-in-" + alias,
            standIn::apply);

    List<String> notBound = new ArrayList<>();
    for (Pair pair : SearchPairCatalog.pairs()) {
      if (ParityBindings.apply(pair, bindings) instanceof NotBound missing) {
        notBound.add(pair + ": " + missing.missing());
      }
    }
    assertEquals(List.of(), notBound);

    Set<String> users = CORPUS.users().stream().map(UserRow::key).collect(Collectors.toSet());
    Set<String> dacs = CORPUS.dacs().stream().map(DacRow::key).collect(Collectors.toSet());
    Set<String> studies = CORPUS.studies().stream().map(StudyRow::key).collect(Collectors.toSet());
    Set<Integer> aliases =
        CORPUS.datasets().stream().map(DatasetRow::alias).collect(Collectors.toSet());
    assertTrue(users.containsAll(fixture.userIds().values()), "user keys");
    assertTrue(users.containsAll(fixture.emails().values()), "email user keys");
    assertTrue(dacs.containsAll(fixture.dacIds().values()), "DAC keys");
    assertTrue(studies.containsAll(fixture.studyIds().values()), "study keys");
    assertTrue(aliases.containsAll(fixture.datasetIds().values()), "dataset aliases");
    assertTrue(aliases.containsAll(fixture.datasetIdentifiers().values()), "identifier aliases");
    assertEquals(1, fixture.institutionIds().size(), "the corpus has one institution");
    assertEquals(
        Set.of(institutionName()),
        Set.copyOf(fixture.institutionIds().values()),
        "the institution key is the name of the corpus's one institution");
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
      ReplayReport report = replay(jdbi, Fixture.read());
      print(report);
      assertReplayPasses(report);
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

  /** The name of the one institution of the corpus, which the fixture names it by. */
  private static String institutionName() {
    return CORPUS.institutionName() != null
        ? CORPUS.institutionName()
        : SearchCorpusLoader.INSTITUTION_NAME;
  }

  private static ReplayReport replay(Jdbi jdbi, Fixture fixture) throws Exception {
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
            new TypedDatasetService(jdbi, visible, new TypedDatasetFilterService(jdbi)),
            new TypedSearchQueries(jdbi, Duration.ofSeconds(30)),
            new TypedSearchConfiguration());
    SearchParityReplayService service =
        new SearchParityReplayService(
            es,
            typed,
            new ElasticSearchDashboardSearchService(es),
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
    return service.replay(new ReplayRequest(List.of(), bindings), true);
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

  private static void assertReplayPasses(ReplayReport report) throws IOException {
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
      if (FAILING.contains(result.status())
          || (result.status() == PairStatus.REFUSED && !expectsRefusal(pair))) {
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
   * other than {@code datasets} (the studies and counts views), or search text.
   */
  private static boolean servedLater(Pair pair) {
    if (pair.node().has("browser")) {
      return true;
    }
    JsonNode typed = pair.typed();
    if (typed == null) {
      return false;
    }
    return LATER_VIEWS.contains(typed.path("view").asText())
        || !typed.path("search").asText("").isEmpty();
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
