package org.broadinstitute.consent.http.searchcorpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DarMetricsDAO;
import org.broadinstitute.consent.http.db.DataAccessRequestDAO;
import org.broadinstitute.consent.http.db.DatasetDAO;
import org.broadinstitute.consent.http.enumeration.AccessEndReason;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.enumeration.VoteType;
import org.broadinstitute.consent.http.models.ApprovedDataset;
import org.broadinstitute.consent.http.models.PublicationCheck;
import org.broadinstitute.consent.http.models.PublicationCheck.Disagreement;
import org.broadinstitute.consent.http.models.PublicationCheck.DocumentScan;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.broadinstitute.consent.http.models.elastic_search.StudyTerm;
import org.broadinstitute.consent.http.models.ontology.DataUseSummary;
import org.broadinstitute.consent.http.models.ontology.DataUseTerm;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetKind;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DarRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DarState;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.Publication;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.StudyRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusBulk.Preset;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusLoader.LoadedCorpus;
import org.broadinstitute.consent.http.service.DatasetDocumentBuilder;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** Reads the loaded rows back by natural key (email, DAC name, study name, alias) with SQL. */
class SearchCorpusLoaderTest extends DAOTestHelper {

  private static final SearchCorpus CORPUS = SearchCorpusCore.build();

  /** The JUnit tag of the tests that load a larger preset. */
  static final String LARGE_CORPUS = "large-search-corpus";

  // Null until the setup reads it: a failed setup must not let the teardown empty the dictionary.
  private Integer lastDictionaryKey;

  /** The truncate before each DAO test keeps the dictionary, so remove the key a load adds. */
  @BeforeEach
  void recordDictionary() {
    lastDictionaryKey =
        Integer.parseInt(rows("SELECT COALESCE(MAX(key_id), 0) FROM dictionary").getFirst());
  }

  @AfterEach
  void removeAddedDictionaryKeys() {
    executeSql("TRUNCATE dataset_property");
    if (lastDictionaryKey != null) {
      executeSql("DELETE FROM dictionary WHERE key_id > " + lastDictionaryKey);
    }
  }

  private static LoadedCorpus load(SearchCorpus corpus) {
    return jdbi.withHandle(h -> SearchCorpusLoader.load(h, corpus));
  }

  /** Each row as its columns joined with {@code |}; SQL null reads as {@code null}. */
  private static List<String> rows(String sql) {
    return jdbi.withHandle(
        h ->
            h.createQuery(sql)
                .map(
                    (rs, ctx) -> {
                      List<String> cells = new ArrayList<>();
                      for (int i = 1; i <= rs.getMetaData().getColumnCount(); i++) {
                        cells.add(rs.getString(i));
                      }
                      return String.join("|", cells);
                    })
                .list());
  }

  private static int count(String table) {
    return Integer.parseInt(rows("SELECT count(*) FROM " + table).getFirst());
  }

  @Test
  void writesOneRowPerCorpusRow() {
    load(CORPUS);
    assertOneRowPerCorpusRow(CORPUS);
  }

  private static void assertOneRowPerCorpusRow(SearchCorpus corpus) {

    long plainRoles =
        corpus.users().stream()
            .flatMap(u -> u.roles().stream())
            .filter(r -> r != UserRoles.CHAIRPERSON && r != UserRoles.MEMBER)
            .count();
    long dacRoles =
        corpus.dacs().stream().mapToLong(d -> d.chairKeys().size() + d.memberKeys().size()).sum();
    assertEquals(corpus.users().size(), count("users"));
    assertEquals(plainRoles + dacRoles, count("user_role"));
    assertEquals(1, count("institution"));
    assertEquals(corpus.dacs().size(), count("dac"));
    assertEquals(corpus.studies().size(), count("study"));
    assertEquals(
        corpus.dacs().stream().mapToInt(d -> d.automationRules().size()).sum(),
        count("dac_rule_settings"));
    // A study property for each list of custodian emails, each list of data tags, and each asset
    // list.
    assertEquals(
        corpus.studies().stream().filter(s -> !s.custodianEmails().isEmpty()).count()
            + corpus.studies().stream().filter(s -> !s.dataTags().isEmpty()).count()
            + assetLists(corpus).values().stream().mapToInt(Map::size).sum(),
        count("study_property"));
    // StudyAssetRecordSync gives each row of a kind with a table its DUOS identifier.
    assertEquals(
        corpus.assets().stream().filter(a -> a.kind().table() != null).count(),
        count("asset_catalog"));
    assertEquals(corpus.datasets().size(), count("dataset"));
    assertEquals(
        corpus.datasets().stream().filter(d -> d.accessManagement() != null).count()
            + corpus.datasets().stream().filter(d -> d.participantCount() != null).count(),
        count("dataset_property"));
    assertEquals(0, count("dataset_search_document"));
    assertEquals(corpus.dars().size(), count("data_access_request"));
    assertEquals(
        corpus.dars().stream()
            .filter(d -> d.parentKey() == null && d.submittedDaysAgo() != null)
            .count(),
        count("dar_collection"));
    assertEquals(
        corpus.dars().stream().map(DarRow::researcherKey).distinct().count(),
        count("library_card"));
    assertEquals(
        corpus.dars().stream()
            .filter(d -> d.approved() != null)
            .mapToInt(d -> d.datasetAliases().size())
            .sum(),
        count("election"));
  }

  /**
   * Each DAR row is as the app writes it: a submitted original in a collection of its own, coded by
   * the app's DAR counter; a closeout in its parent's, with its parent's title, a summary and a
   * supplement that names the signing official; the dates {@code days * 24 + DAR_HOURS} hours ago;
   * the researcher's institution recorded on submission; and Canceled only on the canceled one.
   */
  @Test
  void writesEachDarAsTheAppDoes() {
    LoadedCorpus loaded = load(CORPUS);
    Map<String, DarRow> dars =
        CORPUS.dars().stream().collect(Collectors.toMap(DarRow::key, d -> d));
    Map<String, UserRow> users =
        CORPUS.users().stream().collect(Collectors.toMap(UserRow::key, u -> u));
    Set<String> expected = new HashSet<>();
    for (DarRow dar : CORPUS.dars()) {
      DarRow original = dar.parentKey() == null ? dar : dars.get(dar.parentKey());
      boolean submitted = dar.submittedDaysAgo() != null;
      expected.add(
          String.join(
              "|",
              String.valueOf(loaded.darIds().get(dar.key())),
              submitted ? String.valueOf(loaded.darIds().get(original.key())) : "null",
              dar.parentKey() == null
                  ? "null"
                  : String.valueOf(loaded.darIds().get(original.key())),
              String.valueOf(
                  (submitted ? dar.submittedDaysAgo() * 24 : 0) + SearchCorpusLoader.DAR_HOURS),
              submitted ? "f" : "t",
              "t",
              original.datasetAliases().stream()
                  .sorted()
                  .map(String::valueOf)
                  .collect(Collectors.joining(",")),
              submitted && users.get(dar.researcherKey()).hasInstitution()
                  ? loaded.institutionId() + "|" + SearchCorpusLoader.INSTITUTION_NAME
                  : "null|null",
              "Corpus project " + original.key(),
              dar.canceled() ? "Canceled" : "null",
              dar.parentKey() == null
                  ? "null|null"
                  : "Corpus closeout %s|%s"
                      .formatted(dar.key(), loaded.userIds().get(dar.signingOfficialKey()))));
    }

    assertEquals(
        expected,
        Set.copyOf(
            rows(
                """
                SELECT dar.id,
                  (SELECT o.id FROM data_access_request o
                    WHERE o.collection_id = dar.collection_id AND o.parent_id IS NULL),
                  dar.parent_id, ROUND(EXTRACT(EPOCH FROM now() - dar.create_date) / 3600),
                  dar.submission_date IS NULL,
                  dar.institution_snapshot_date IS NOT DISTINCT FROM dar.submission_date
                    AND (dar.submission_date IS NULL
                      OR dar.submission_date = dar.create_date),
                  (SELECT string_agg(d.alias::text, ',' ORDER BY d.alias) FROM dar_dataset dd
                    JOIN dataset d ON d.dataset_id = dd.dataset_id
                    WHERE dd.reference_id = dar.reference_id),
                  dar.institution_id, dar.institution_name, dar.data->>'projectTitle',
                  dar.data->>'status', dar.data->>'progressReportSummary',
                  dar.data->'closeoutSupplement'->>'signingOfficialId'
                FROM data_access_request dar
                """)));
    long collections =
        CORPUS.dars().stream()
            .filter(d -> d.parentKey() == null && d.submittedDaysAgo() != null)
            .count();
    assertEquals(
        java.util.stream.LongStream.rangeClosed(1, collections)
            .mapToObj(n -> "DAR-" + n)
            .collect(Collectors.toSet()),
        Set.copyOf(rows("SELECT dar_code FROM dar_collection")));
    assertEquals(List.of(String.valueOf(collections)), rows("SELECT count FROM counter"));
  }

  /**
   * The app's own rules give each original DAR the state that {@link SearchCorpus#darStates()}
   * gives it: only an approved DAR grants access (DataAccessRequestDAO.findApprovedDARsByDatasetId,
   * DatasetDAO.getApprovedDatasets), and the access of a closed-out or expired DAR has ended for
   * that reason (DarMetricsDAO.findExpirations).
   */
  @Test
  void theAppGivesEachDarItsState() {
    LoadedCorpus loaded = load(CORPUS);
    assertDarStates(CORPUS, loaded);
  }

  private static void assertDarStates(SearchCorpus corpus, LoadedCorpus loaded) {
    Map<String, DarRow> dars =
        corpus.dars().stream().collect(Collectors.toMap(DarRow::key, d -> d));
    Map<String, String> keyOfDarId = new HashMap<>();
    loaded.darIds().forEach((key, id) -> keyOfDarId.put(String.valueOf(id), key));
    Map<String, String> darOfCollection = new HashMap<>();
    rows("SELECT collection_id, id FROM data_access_request WHERE parent_id IS NULL")
        .forEach(r -> darOfCollection.put(r.split("\\|")[0], keyOfDarId.get(r.split("\\|")[1])));
    Instant now = Instant.now();
    Map<String, AccessEndReason> ends = new HashMap<>();
    jdbi.onDemand(DarMetricsDAO.class)
        .findExpirations(Instant.EPOCH, now, null, now, corpus.dars().size(), 0)
        .forEach(e -> ends.put(darOfCollection.get(String.valueOf(e.collectionId())), e.reason()));
    DataAccessRequestDAO darDAO = jdbi.onDemand(DataAccessRequestDAO.class);
    DatasetDAO datasetDAO = jdbi.onDemand(DatasetDAO.class);

    corpus
        .darStates()
        .forEach(
            (key, state) -> {
              DarRow dar = dars.get(key);
              boolean grants =
                  dar.datasetAliases().stream()
                      .allMatch(
                          a ->
                              darDAO
                                  .findApprovedDARsByDatasetId(loaded.datasetIds().get(a))
                                  .stream()
                                  .anyMatch(d -> d.getId().equals(loaded.darIds().get(key))));
              assertEquals(state == DarState.APPROVED, grants, key);
              AccessEndReason end =
                  switch (state) {
                    case CLOSED_OUT -> AccessEndReason.CLOSED_OUT;
                    case EXPIRED -> AccessEndReason.EXPIRED;
                    default -> null;
                  };
              assertEquals(end, ends.get(key), key);
            });
    // A researcher may have several DARs: the app lists the datasets of the approved ones.
    Map<String, Set<Integer>> approvedAliases = new HashMap<>();
    corpus
        .dars()
        .forEach(d -> approvedAliases.computeIfAbsent(d.researcherKey(), k -> new HashSet<>()));
    corpus
        .darStates()
        .forEach(
            (key, state) -> {
              if (state == DarState.APPROVED) {
                approvedAliases
                    .get(dars.get(key).researcherKey())
                    .addAll(dars.get(key).datasetAliases());
              }
            });
    approvedAliases.forEach(
        (researcher, aliases) ->
            assertEquals(
                aliases,
                datasetDAO.getApprovedDatasets(loaded.userIds().get(researcher)).stream()
                    .map(ApprovedDataset::getAlias)
                    .collect(Collectors.toSet()),
                researcher));
  }

  /**
   * Each dataset of a decided DAR has one Closed DataAccess election an hour after the DAR, with
   * the votes the app opens: a DAC vote for each chair and member, and CHAIRPERSON, FINAL and
   * AGREEMENT votes for each chair. Only the first chair's FINAL vote is cast, with the decision.
   */
  @Test
  void opensEachElectionWithTheAppsVotes() {
    assertVotes(CORPUS, load(CORPUS));
  }

  /** The decided DARs are in DAC A, which has no member: give it the members of DAC B. */
  @Test
  void opensADacVoteForEachMember() {
    DacRow b =
        CORPUS.dacs().stream()
            .filter(d -> d.key().equals(SearchCorpusCore.DAC_B))
            .findFirst()
            .get();
    SearchCorpus corpus =
        new SearchCorpus(
            CORPUS.users(),
            CORPUS.dacs().stream()
                .map(
                    d ->
                        d.key().equals(SearchCorpusCore.DAC_A)
                            ? new DacRow(d.key(), d.name(), d.chairKeys(), b.memberKeys())
                            : d)
                .toList(),
            CORPUS.studies(),
            CORPUS.datasets(),
            CORPUS.assets(),
            CORPUS.dars());
    assertVotes(corpus, load(corpus));
  }

  private static void assertVotes(SearchCorpus corpus, LoadedCorpus loaded) {
    Map<String, DacRow> dacs =
        corpus.dacs().stream().collect(Collectors.toMap(DacRow::key, d -> d));
    Map<Integer, String> dacOfAlias = new HashMap<>();
    corpus.datasets().forEach(d -> dacOfAlias.put(d.alias(), d.dacKey()));
    Set<String> expected = new HashSet<>();
    for (DarRow dar : corpus.dars().stream().filter(d -> d.approved() != null).toList()) {
      for (Integer alias : dar.datasetAliases()) {
        DacRow dac = dacs.get(dacOfAlias.get(alias));
        String decider = dac.chairKeys().iterator().next();
        String election =
            "%s|%s|Closed|%d"
                .formatted(
                    loaded.darIds().get(dar.key()),
                    loaded.datasetIds().get(alias),
                    dar.submittedDaysAgo() * 24 + SearchCorpusLoader.DAR_HOURS - 1);
        for (String chair : dac.chairKeys()) {
          for (VoteType type :
              List.of(VoteType.DAC, VoteType.CHAIRPERSON, VoteType.FINAL, VoteType.AGREEMENT)) {
            String vote =
                type == VoteType.FINAL && chair.equals(decider)
                    ? (dar.approved() ? "t" : "f")
                    : "null";
            expected.add(
                "%s|%s|%s|%s"
                    .formatted(election, type.getValue(), loaded.userIds().get(chair), vote));
          }
        }
        for (String member : dac.memberKeys()) {
          expected.add("%s|DAC|%s|null".formatted(election, loaded.userIds().get(member)));
        }
      }
    }

    assertEquals(
        expected,
        Set.copyOf(
            rows(
                """
                SELECT dar.id, e.dataset_id, e.status,
                  ROUND(EXTRACT(EPOCH FROM now() - e.create_date) / 3600), v.type, v.user_id,
                  v.vote
                FROM election e
                JOIN data_access_request dar ON dar.reference_id = e.reference_id
                JOIN vote v ON v.election_id = e.election_id
                WHERE e.election_type = 'DataAccess' AND v.create_date = e.create_date
                  AND v.update_date IS NOT DISTINCT FROM
                    CASE WHEN v.vote IS NOT NULL THEN e.create_date END
                """)));
    assertEquals(expected.size(), count("vote"));
  }

  /** The small preset, the core with a seeded bulk, loads in each test run: the app reads it. */
  @Test
  void loadsTheSmallPreset() {
    SearchCorpus corpus = SearchCorpusBulk.corpus(Preset.SMALL);
    LoadedCorpus loaded = load(corpus);

    assertOneRowPerCorpusRow(corpus);
    assertDarStates(corpus, loaded);
    assertVotes(corpus, loaded);
    // The load analyzes its tables, so a query over a large load gets a plan for its size.
    assertEquals(
        List.of(String.valueOf(count("vote"))),
        rows("SELECT reltuples::bigint FROM pg_class WHERE relname = 'vote'"));
  }

  /**
   * The larger presets load only where the {@value #LARGE_CORPUS} tag is not excluded: the {@code
   * ci} profile in pom.xml excludes it, so CI generates them (SearchCorpusBulkTest) but does not
   * load them. Locally, nothing is excluded.
   */
  @ParameterizedTest
  @EnumSource(value = Preset.class, names = "SMALL", mode = EnumSource.Mode.EXCLUDE)
  @Tag(LARGE_CORPUS)
  void loadsALargerPreset(Preset preset) {
    SearchCorpus corpus = SearchCorpusBulk.corpus(preset);
    LoadedCorpus loaded = load(corpus);

    assertOneRowPerCorpusRow(corpus);
    assertVotes(corpus, loaded);
  }

  @Test
  void rejectsABrokenDarAndLeavesNoRow() {
    Map<String, DarRow> dars =
        CORPUS.dars().stream().collect(Collectors.toMap(DarRow::key, d -> d));
    DarRow closeout =
        CORPUS.dars().stream().filter(d -> d.parentKey() != null).findFirst().orElseThrow();
    DarRow parent = dars.get(closeout.parentKey());
    String researcher = parent.researcherKey();
    String official = closeout.signingOfficialKey();
    List<Integer> aliases = parent.datasetAliases();
    int age = closeout.submittedDaysAgo();
    String draft = SearchCorpusCore.darKey(DarState.DRAFT);
    String approved = SearchCorpusCore.darKey(DarState.APPROVED);
    assertRejects("Duplicate DAR key: " + parent.key(), parent);
    assertRejects(
        "Unknown user key: no-such-user", dar("no-such-user", null, aliases, 1, false, null));
    assertRejects(
        "Unknown dataset alias key: -1", dar(researcher, null, List.of(-1), 1, false, null));
    assertRejects("DAR d names no dataset", dar(researcher, null, List.of(), 1, false, null));
    assertRejects(
        "DAR d is not a closeout but names a signing official",
        dar(researcher, null, aliases, 1, false, official));
    assertRejects(
        "Unknown DAR key: no-such-dar",
        dar(researcher, "no-such-dar", aliases, 1, false, official));
    assertRejects(
        "Unknown user key: null", dar(researcher, parent.key(), aliases, age, false, null));
    assertRejects(
        "DAR d closes out a closeout",
        dar(researcher, closeout.key(), aliases, 0, false, official));
    assertRejects(
        "DAR d closes out a draft or a canceled DAR",
        dar(dars.get(draft).researcherKey(), draft, aliases, 0, false, official));
    assertRejects(
        "DAR d does not name each dataset of its collection",
        dar(researcher, parent.key(), List.of(), age, false, official));
    String canceled = SearchCorpusCore.darKey(DarState.CANCELED);
    assertRejects(
        "DAR d closes out a draft or a canceled DAR",
        dar(dars.get(canceled).researcherKey(), canceled, aliases, 0, false, official));
    assertRejects(
        "DAR d is canceled or decided",
        new DarRow(
            "d", dars.get(approved).researcherKey(), approved, aliases, 0, false, true, official));
    assertRejects(
        "DAR d is a second closeout of its collection",
        dar(researcher, parent.key(), aliases, age, false, official));
    assertRejects(
        "DAR d is not by the researcher of its parent",
        dar(researcher, approved, aliases, 0, false, official));
    assertRejects(
        "DAR d is not newer than its parent",
        dar(
            dars.get(approved).researcherKey(),
            approved,
            aliases,
            dars.get(approved).submittedDaysAgo(),
            false,
            official));
    assertRejects(
        "DAR d is canceled or decided",
        dar(dars.get(approved).researcherKey(), approved, aliases, 0, true, official));
    String submitted = SearchCorpusCore.darKey(DarState.SUBMITTED);
    assertRejects("DAR d is not by a researcher", dar(official, null, aliases, 1, false, null));
    assertRejects(
        "DAR d is submitted in the future", dar(researcher, null, aliases, -1, false, null));
    assertRejects(
        "DAR d is a draft but canceled or decided",
        dar(researcher, null, aliases, null, true, null));
    assertRejects(
        "DAR d is a draft but canceled or decided",
        new DarRow("d", researcher, null, aliases, null, false, true, null));
    assertRejects(
        "DAR d is canceled but decided",
        new DarRow("d", researcher, null, aliases, 1, true, true, null));
    assertRejects(
        "DAR d is decided on a dataset whose DAC has no chair",
        new DarRow(
            "d", researcher, null, dars.get(submitted).datasetAliases(), 1, false, true, null));
    assertRejects(
        "DAR d names no signing official at the researcher's institution",
        dar(dars.get(approved).researcherKey(), approved, aliases, 0, false, researcher));
  }

  /** A DAR keyed {@code d} without elections, for the rules of {@link SearchCorpusLoader}. */
  private static DarRow dar(
      String researcher,
      String parent,
      List<Integer> aliases,
      Integer age,
      boolean canceled,
      String official) {
    return new DarRow("d", researcher, parent, aliases, age, canceled, null, official);
  }

  /** Loading the corpus with this DAR fails with this message and leaves no row. */
  private static void assertRejects(String message, DarRow dar) {
    IllegalArgumentException e =
        assertThrows(IllegalArgumentException.class, () -> load(withDar(dar)), message);
    assertEquals(message, e.getMessage());
    assertEquals(0, count("users"));
    assertEquals(0, count("data_access_request"));
    assertEquals(0, count("library_card"));
  }

  /** The closeout's signing official and its researcher must each have the one institution. */
  @Test
  void rejectsACloseoutOutsideTheResearchersInstitution() {
    DarRow closeout =
        CORPUS.dars().stream().filter(d -> d.parentKey() != null).findFirst().orElseThrow();
    for (String key : List.of(closeout.signingOfficialKey(), closeout.researcherKey())) {
      List<UserRow> users =
          CORPUS.users().stream()
              .map(
                  u ->
                      u.key().equals(key)
                          ? new UserRow(u.key(), u.email(), u.displayName(), u.roles(), false)
                          : u)
              .toList();
      SearchCorpus corpus =
          new SearchCorpus(
              users,
              CORPUS.dacs(),
              CORPUS.studies(),
              CORPUS.datasets(),
              CORPUS.assets(),
              CORPUS.dars());

      IllegalArgumentException e =
          assertThrows(IllegalArgumentException.class, () -> load(corpus), key);
      assertEquals(
          "DAR %s names no signing official at the researcher's institution"
              .formatted(closeout.key()),
          e.getMessage());
    }
  }

  private static SearchCorpus withDar(DarRow dar) {
    List<DarRow> dars = new ArrayList<>(CORPUS.dars());
    dars.add(dar);
    return new SearchCorpus(
        CORPUS.users(), CORPUS.dacs(), CORPUS.studies(), CORPUS.datasets(), CORPUS.assets(), dars);
  }

  @Test
  void returnsTheIdOfEachKey() {
    LoadedCorpus loaded = load(CORPUS);

    assertEquals(
        rowsOf(keys(CORPUS.users(), UserRow::key, UserRow::email), loaded.userIds()),
        Set.copyOf(rows("SELECT email, user_id FROM users")));
    assertEquals(
        rowsOf(keys(CORPUS.dacs(), DacRow::key, DacRow::name), loaded.dacIds()),
        Set.copyOf(rows("SELECT name, dac_id FROM dac")));
    assertEquals(
        rowsOf(keys(CORPUS.studies(), StudyRow::key, StudyRow::name), loaded.studyIds()),
        Set.copyOf(rows("SELECT name, study_id FROM study")));
    assertEquals(
        CORPUS.datasets().stream()
            .map(d -> d.alias() + "|" + loaded.datasetIds().get(d.alias()))
            .collect(Collectors.toSet()),
        Set.copyOf(rows("SELECT alias, dataset_id FROM dataset")));
  }

  @Test
  void givesEachUserTheirRoles() {
    load(CORPUS);

    // Each role as (email, role, DAC name), so a double insert or a wrong DAC both show.
    Map<String, String> emails = keys(CORPUS.users(), UserRow::key, UserRow::email);
    Set<String> expected = new HashSet<>();
    for (UserRow user : CORPUS.users()) {
      user.roles().stream()
          .filter(r -> r != UserRoles.CHAIRPERSON && r != UserRoles.MEMBER)
          .forEach(r -> expected.add(user.email() + "|" + r.getRoleName() + "|null"));
    }
    for (DacRow dac : CORPUS.dacs()) {
      String chair = "|" + UserRoles.CHAIRPERSON.getRoleName() + "|" + dac.name();
      String member = "|" + UserRoles.MEMBER.getRoleName() + "|" + dac.name();
      dac.chairKeys().forEach(k -> expected.add(emails.get(k) + chair));
      dac.memberKeys().forEach(k -> expected.add(emails.get(k) + member));
    }
    List<String> actual =
        rows(
            """
            SELECT u.email, r.name, d.name FROM user_role ur
            JOIN users u ON u.user_id = ur.user_id
            JOIN roles r ON r.role_id = ur.role_id
            LEFT JOIN dac d ON d.dac_id = ur.dac_id
            """);
    assertEquals(expected.size(), actual.size());
    assertEquals(expected, Set.copyOf(actual));

    // A user has Chairperson or Member in some DAC exactly when the user row declares the role.
    for (UserRow user : CORPUS.users()) {
      for (UserRoles dacRole : List.of(UserRoles.CHAIRPERSON, UserRoles.MEMBER)) {
        String prefix = user.email() + "|" + dacRole.getRoleName() + "|";
        boolean inDac = actual.stream().anyMatch(r -> r.startsWith(prefix));
        assertEquals(user.roles().contains(dacRole), inDac, user.key() + " " + dacRole);
      }
    }
  }

  @Test
  void givesAnInstitutionToEachUserButOne() {
    LoadedCorpus loaded = load(CORPUS);

    String noInstitution =
        keys(CORPUS.users(), UserRow::key, UserRow::email).get(SearchCorpusCore.NO_INSTITUTION);
    assertEquals(
        List.of(noInstitution), rows("SELECT email FROM users WHERE institution_id IS NULL"));
    assertEquals(
        List.of(loaded.institutionId() + "|" + SearchCorpusLoader.INSTITUTION_NAME),
        rows(
            """
            SELECT DISTINCT i.institution_id, i.institution_name FROM users u
            JOIN institution i ON i.institution_id = u.institution_id
            """));
  }

  @Test
  void rejectsAnUnknownUserKeyAndLeavesNoRow() {
    for (DacRow broken :
        List.of(
            new DacRow("dac-x", "Corpus DAC X", Set.of("no-such-chair"), Set.of()),
            new DacRow("dac-x", "Corpus DAC X", Set.of(), Set.of("no-such-member")))) {
      List<DacRow> dacs = new ArrayList<>(CORPUS.dacs());
      dacs.add(broken);
      SearchCorpus corpus =
          new SearchCorpus(CORPUS.users(), dacs, CORPUS.studies(), CORPUS.datasets());
      IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> load(corpus));
      assertTrue(e.getMessage().contains("Unknown user key: no-such-"), e.getMessage());
      assertEquals(0, count("users"));
      assertEquals(0, count("dac"));
    }
  }

  @Test
  void rejectsADuplicateKey() {
    List<DacRow> dacs = new ArrayList<>(CORPUS.dacs());
    dacs.add(new DacRow(SearchCorpusCore.DAC_A, "Another DAC A", Set.of(), Set.of()));
    SearchCorpus corpus =
        new SearchCorpus(CORPUS.users(), dacs, CORPUS.studies(), CORPUS.datasets());
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> load(corpus));
    assertEquals("Duplicate DAC key: " + SearchCorpusCore.DAC_A, e.getMessage());
    assertEquals(0, count("users"));
  }

  /** A repeated user row has a repeated email too: the key check must come before the insert. */
  @Test
  void rejectsARepeatedUserRow() {
    List<UserRow> users = new ArrayList<>(CORPUS.users());
    UserRow first = users.getFirst();
    users.add(first);
    SearchCorpus corpus =
        new SearchCorpus(users, CORPUS.dacs(), CORPUS.studies(), CORPUS.datasets());
    IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> load(corpus));
    assertEquals("Duplicate user key: " + first.key(), e.getMessage());
    assertEquals(0, count("users"));
  }

  @Test
  void rejectsADacRoleThatNoDacGivesOrADacThatNamesAUserWithoutTheRole() {
    String researcher = SearchCorpusCore.roleUserKey(Set.of(UserRoles.RESEARCHER));
    List<UserRow> users = new ArrayList<>(CORPUS.users());
    users.add(
        new UserRow(
            "member-of-no-dac",
            "corpus-member-of-no-dac@" + SearchCorpus.EMAIL_DOMAIN,
            "Corpus member of no DAC",
            Set.of(UserRoles.MEMBER),
            true));
    List<DacRow> dacs = new ArrayList<>(CORPUS.dacs());
    dacs.add(new DacRow("dac-x", "Corpus DAC X", Set.of(researcher), Set.of()));
    for (SearchCorpus corpus :
        List.of(
            new SearchCorpus(users, CORPUS.dacs(), CORPUS.studies(), CORPUS.datasets()),
            new SearchCorpus(CORPUS.users(), dacs, CORPUS.studies(), CORPUS.datasets()))) {
      IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> load(corpus));
      assertTrue(e.getMessage().contains("do not match the DACs"), e.getMessage());
      assertEquals(0, count("users"));
    }
  }

  @Test
  void rejectsAHandleWithAnOpenTransaction() {
    assertThrows(
        IllegalStateException.class,
        () -> jdbi.useTransaction(h -> SearchCorpusLoader.load(h, CORPUS)));
    assertEquals(0, count("users"));
  }

  @Test
  void storesEachStudyAsGiven() {
    load(CORPUS);

    Map<String, String> emails = keys(CORPUS.users(), UserRow::key, UserRow::email);
    Map<String, String> studies =
        byName(
            """
            SELECT s.name, s.description, s.public_visibility, u.email FROM study s
            JOIN users u ON u.user_id = s.create_user_id
            """);
    Map<String, String> custodians =
        byName(
            """
            SELECT s.name, sp.type, sp.value FROM study_property sp
            JOIN study s ON s.study_id = sp.study_id WHERE sp.key = 'dataCustodianEmail'
            """);
    assertEquals(CORPUS.studies().size(), studies.size());
    for (StudyRow study : CORPUS.studies()) {
      String visibility = study.publicVisibility() ? "t" : "f";
      assertEquals(
          String.join(
              "|", study.name(), study.description(), visibility, emails.get(study.creatorKey())),
          studies.get(study.name()));
      String custodian = custodians.get(study.name());
      if (study.custodianEmails().isEmpty()) {
        assertEquals(null, custodian, study.key());
        continue;
      }
      String[] cells = custodian.split("\\|", 3);
      assertEquals("json", cells[1]);
      List<String> stored =
          GsonUtil.getInstance().fromJson(cells[2], new TypeToken<List<String>>() {}.getType());
      assertEquals(study.custodianEmails(), stored);
    }
    // The custodian email keeps its surrounding spaces, as a submitter typed it.
    assertTrue(custodians.get("Corpus private study").contains("\"  corpus-custodian@"));
  }

  @Test
  void storesEachDatasetAsGiven() {
    load(CORPUS);

    Map<String, String> emails = keys(CORPUS.users(), UserRow::key, UserRow::email);
    Map<String, String> dacNames = keys(CORPUS.dacs(), DacRow::key, DacRow::name);
    Map<String, String> studyNames = keys(CORPUS.studies(), StudyRow::key, StudyRow::name);
    Map<String, String> datasets =
        byName(
            """
            SELECT d.alias, d.name, s.name, dac.name, u.email, d.dac_approval, p.property_value,
              d.data_use
            FROM dataset d
            LEFT JOIN study s ON s.study_id = d.study_id
            LEFT JOIN dac ON dac.dac_id = d.dac_id
            JOIN users u ON u.user_id = d.create_user_id
            LEFT JOIN dataset_property p ON p.dataset_id = d.dataset_id
              AND p.schema_property = 'accessManagement' AND p.property_type = 'string'
              AND p.property_key =
                (SELECT MIN(key_id) FROM dictionary WHERE LOWER(key) = 'access management')
            """);
    assertEquals(CORPUS.datasets().size(), datasets.size());
    for (DatasetRow dataset : CORPUS.datasets()) {
      String approval = dataset.dacApproval() == null ? "null" : dataset.dacApproval() ? "t" : "f";
      // A null study or DAC key reads as "null", as the SQL null of a dataset without one.
      assertEquals(
          String.join(
              "|",
              String.valueOf(dataset.alias()),
              dataset.name(),
              String.valueOf(studyNames.get(dataset.studyKey())),
              String.valueOf(dacNames.get(dataset.dacKey())),
              emails.get(dataset.creatorKey()),
              approval,
              String.valueOf(dataset.accessManagement()),
              dataset.dataUse() != null ? dataset.dataUse() : SearchCorpusLoader.DATA_USE),
          datasets.get(String.valueOf(dataset.alias())),
          dataset.identifier());
    }
    assertEquals(1, rows("SELECT alias FROM dataset WHERE study_id IS NULL").size());
  }

  @Test
  void setsThePublicationDatesOfEachPublication() {
    load(CORPUS);

    // Written out, not read from SearchCorpus, so a wrong flag there shows: indexed|confirmed.
    Map<Publication, String> dates =
        Map.of(
            Publication.PUBLISHED, "t|t",
            Publication.UNPUBLISHED, "f|f",
            Publication.INDEXED_WITHOUT_DOCUMENT, "t|f",
            Publication.DOCUMENT_WITHOUT_INDEXED_DATE, "f|f",
            Publication.CONFIRMED_WITHOUT_INDEXED_DATE, "f|t",
            Publication.INDEXED_UNCONFIRMED, "t|f",
            Publication.CONFIRMED_WITHOUT_DOCUMENT, "f|t",
            Publication.DATES_WITHOUT_DOCUMENT, "t|t");
    assertEquals(Set.of(Publication.values()), dates.keySet());
    assertEquals(
        CORPUS.datasets().stream()
            .map(d -> d.alias() + "|" + dates.get(d.publication()))
            .collect(Collectors.toSet()),
        Set.copyOf(
            rows(
                """
                SELECT alias, indexed_date IS NOT NULL, index_confirmed_date IS NOT NULL
                FROM dataset
                """)));
    // Fixed dates, so two loads give equal rows. A dataset has an approval date only with a
    // decision.
    assertEquals(
        "true|true|true",
        jdbi.withHandle(
            h ->
                h.createQuery(
                        """
                        SELECT bool_and(indexed_date = :indexed)::text || '|'
                            || bool_and(index_confirmed_date = :confirmed)::text || '|'
                            || bool_and(create_date IS NOT DISTINCT FROM :date
                              AND update_date IS NOT DISTINCT FROM :date
                              AND dac_approval_date IS NOT DISTINCT FROM
                                CASE WHEN dac_approval IS NULL THEN NULL ELSE create_date END)::text
                        FROM dataset
                        """)
                    .bind("indexed", SearchCorpusLoader.INDEXED_DATE)
                    .bind("confirmed", SearchCorpusLoader.INDEX_CONFIRMED_DATE)
                    .bind("date", SearchCorpusLoader.DATASET_DATE)
                    .mapTo(String.class)
                    .one()));
  }

  /**
   * The publication check of production, reading the loaded rows with DatasetDAO.findIndexStates,
   * reports each dataset as its {@link Publication} says. The loader writes no Elasticsearch
   * document, so the scan is the corpus's own list of datasets with one.
   */
  @Test
  void theCheckReportsEachLoadedPublicationAsItSays() {
    LoadedCorpus loaded = load(CORPUS);
    List<String> documentIds =
        CORPUS.aliasesWithDocument().stream()
            .map(a -> String.valueOf(loaded.datasetIds().get(a)))
            .toList();
    Map<Disagreement, List<Integer>> expected = new EnumMap<>(Disagreement.class);
    CORPUS.datasets().stream()
        .filter(d -> d.publication().disagreement() != null)
        .sorted(Comparator.comparing(d -> loaded.datasetIds().get(d.alias())))
        .forEach(
            d ->
                expected
                    .computeIfAbsent(d.publication().disagreement(), k -> new ArrayList<>())
                    .add(loaded.datasetIds().get(d.alias())));

    PublicationCheck check =
        PublicationCheck.of(
            new DocumentScan(documentIds, null), jdbi.onDemand(DatasetDAO.class).findIndexStates());

    assertTrue(check.complete());
    assertEquals(expected, check.disagreements());
  }

  @Test
  void rejectsABrokenStudyOrDatasetAndLeavesNoRow() {
    DatasetRow first = CORPUS.datasets().getFirst();
    StudyRow study = CORPUS.studies().getFirst();
    String creator = first.creatorKey();
    Publication published = Publication.PUBLISHED;
    Map<String, SearchCorpus> broken =
        Map.of(
            "Unknown study key: no-such-study",
            withDataset(
                new DatasetRow(1, "x", "no-such-study", null, creator, null, null, published)),
            "Unknown DAC key: no-such-dac",
            withDataset(
                new DatasetRow(1, "x", null, "no-such-dac", creator, null, null, published)),
            "Unknown user key: no-such-user",
            withDataset(new DatasetRow(1, "x", null, null, "no-such-user", null, null, published)),
            "Duplicate dataset alias: " + first.alias(),
            withDataset(first),
            "Unknown user key: no-such-creator",
            withStudy(new StudyRow("s", "x", "x", true, "no-such-creator", List.of())),
            "Duplicate study key: " + study.key(),
            // The repeated row keeps its name, so the key check must come before the insert.
            withStudy(study));
    broken.forEach(
        (message, corpus) -> {
          IllegalArgumentException e =
              assertThrows(IllegalArgumentException.class, () -> load(corpus));
          assertEquals(message, e.getMessage());
          assertEquals(0, count("users"));
          assertEquals(0, count("study"));
          assertEquals(0, count("dataset"));
          // Datasets load after the asset sync, so its rows must roll back too.
          assertEquals(0, count("study_property"));
          assertEquals(0, count("study_model"));
          assertEquals(0, count("study_workspace"));
          assertEquals(0, count("study_biospecimen"));
          assertEquals(0, count("asset_catalog"));
        });
  }

  private static SearchCorpus withDataset(DatasetRow dataset) {
    List<DatasetRow> datasets = new ArrayList<>(CORPUS.datasets());
    datasets.add(dataset);
    return new SearchCorpus(
        CORPUS.users(), CORPUS.dacs(), CORPUS.studies(), datasets, CORPUS.assets());
  }

  private static SearchCorpus withStudy(StudyRow study) {
    List<StudyRow> studies = new ArrayList<>(CORPUS.studies());
    studies.add(study);
    return new SearchCorpus(CORPUS.users(), CORPUS.dacs(), studies, CORPUS.datasets());
  }

  /** Each row by its first column. */
  private static Map<String, String> byName(String sql) {
    return rows(sql).stream()
        .collect(Collectors.toMap(r -> r.substring(0, r.indexOf('|')), r -> r));
  }

  /**
   * Each list keeps its entries in corpus order, since the planned assets view of the typed search
   * keys an entry of a kind without a table by its position. For these entries the sync adds only
   * the row id of a kind with a table. It would also drop a {@code duosIdentifier} and settle a
   * biospecimen's {@code sampleId} (StudyAssetRecordSync.settleSampleId), but each corpus
   * biospecimen has a text {@code sampleId} and no entry has a {@code duosIdentifier}.
   */
  @Test
  void storesEachAssetListInCorpusOrder() {
    LoadedCorpus loaded = load(CORPUS);

    assetLists(CORPUS)
        .forEach(
            (studyKey, byKind) ->
                byKind.forEach(
                    (kind, assets) -> {
                      Integer studyId = loaded.studyIds().get(studyKey);
                      JsonArray stored =
                          jdbi.withHandle(h -> SearchCorpusLoader.storedList(h, studyId, kind));
                      String idField = SearchCorpusLoader.ROW_ID_FIELDS.get(kind);
                      List<JsonElement> withoutIds =
                          stored.asList().stream()
                              .map(
                                  e -> {
                                    JsonObject entry = e.getAsJsonObject().deepCopy();
                                    if (idField != null) {
                                      assertTrue(entry.has(idField), studyKey + " " + kind);
                                      entry.remove(idField);
                                    }
                                    return (JsonElement) entry;
                                  })
                              .toList();

                      assertEquals(
                          assets.stream().map(a -> JsonParser.parseString(a.entry())).toList(),
                          withoutIds,
                          studyKey + " " + kind);
                    }));
  }

  /**
   * StudyAssetRecordSync writes one live row for each asset of a kind with a table, and the id
   * returned for each asset is the row with that asset's name or sample id.
   */
  @Test
  void returnsTheRowOfEachAssetOfAKindWithATable() {
    LoadedCorpus loaded = load(CORPUS);

    Set<String> expected = new HashSet<>();
    Set<String> actual = new HashSet<>();
    for (AssetKind kind : SearchCorpusLoader.ROW_ID_FIELDS.keySet()) {
      CORPUS.assets().stream()
          .filter(a -> a.kind() == kind)
          .forEach(
              a ->
                  expected.add(
                      "%s|%s|%s|%s"
                          .formatted(
                              kind.table(),
                              loaded.studyIds().get(a.studyKey()),
                              loaded.assetRowIds().get(a.key()),
                              text(
                                  JsonParser.parseString(a.entry()).getAsJsonObject(),
                                  kind == AssetKind.BIOSPECIMENS ? "sampleId" : "name"))));
      String idColumn = kind.table().substring("study_".length()) + "_id";
      String labelColumn = kind == AssetKind.BIOSPECIMENS ? "sample_id" : "name";
      rows("SELECT study_id, %s, %s FROM %s WHERE retired_date IS NULL"
              .formatted(idColumn, labelColumn, kind.table()))
          .forEach(r -> actual.add(kind.table() + "|" + r));
    }

    assertEquals(expected, actual);
    assertEquals(
        CORPUS.assets().stream()
            .filter(a -> a.kind().table() != null)
            .map(AssetRow::key)
            .collect(Collectors.toSet()),
        loaded.assetRowIds().keySet());
    // The sync reads the filtered fields of an entry into the columns of its row.
    assertEquals(
        CORPUS.assets().stream()
            .filter(a -> a.kind() == AssetKind.MODELS)
            .map(
                a -> {
                  JsonObject entry = JsonParser.parseString(a.entry()).getAsJsonObject();
                  return String.join(
                      "|",
                      String.valueOf(loaded.assetRowIds().get(a.key())),
                      text(entry, "name"),
                      text(entry, "format"),
                      text(entry, "license"),
                      text(entry, "accessManagement"));
                })
            .collect(Collectors.toSet()),
        Set.copyOf(
            rows("SELECT model_id, name, format, license, access_management FROM study_model")));
  }

  @Test
  void rejectsABrokenAssetAndLeavesNoRow() {
    AssetRow first = CORPUS.assets().getFirst();
    Map<AssetRow, String> broken =
        Map.of(
            new AssetRow("asset-of-no-study", "no-such-study", first.kind(), first.entry()),
            "Unknown study key: no-such-study",
            new AssetRow("asset-not-an-object", first.studyKey(), first.kind(), "[]"),
            "Asset asset-not-an-object is not a JSON object",
            new AssetRow("asset-not-json", first.studyKey(), first.kind(), "{"),
            "Asset asset-not-json is not a JSON object",
            first,
            "Duplicate asset key: " + first.key());

    broken.forEach(
        (asset, message) -> {
          IllegalArgumentException e =
              assertThrows(
                  IllegalArgumentException.class, () -> load(withAsset(asset)), asset.key());
          assertEquals(message, e.getMessage());
        });
    assertEquals(0, count("study"));
    assertEquals(0, count("study_property"));
    assertEquals(0, count("study_model"));
    assertEquals(0, count("asset_catalog"));
  }

  /** The asset lists of the corpus, by study and kind, each in corpus order. */
  private static Map<String, Map<AssetKind, List<AssetRow>>> assetLists(SearchCorpus corpus) {
    Map<String, Map<AssetKind, List<AssetRow>>> lists = new HashMap<>();
    corpus
        .assets()
        .forEach(
            a ->
                lists
                    .computeIfAbsent(a.studyKey(), k -> new EnumMap<>(AssetKind.class))
                    .computeIfAbsent(a.kind(), k -> new ArrayList<>())
                    .add(a));
    return lists;
  }

  /** The text of a field, or {@code null} for an absent one, as {@link #rows} reads SQL null. */
  private static String text(JsonObject entry, String field) {
    return entry.has(field) ? entry.get(field).getAsString() : "null";
  }

  private static SearchCorpus withAsset(AssetRow asset) {
    List<AssetRow> assets = new ArrayList<>(CORPUS.assets());
    assets.add(asset);
    return new SearchCorpus(
        CORPUS.users(), CORPUS.dacs(), CORPUS.studies(), CORPUS.datasets(), assets);
  }

  private static <T> Map<String, String> keys(
      List<T> rows, Function<T, String> key, Function<T, String> value) {
    return rows.stream().collect(Collectors.toMap(key, value));
  }

  /** Each key's natural name with its id, after checking that both maps hold the same keys. */
  private static Set<String> rowsOf(Map<String, String> names, Map<String, Integer> ids) {
    assertEquals(names.keySet(), ids.keySet());
    return names.keySet().stream()
        .map(k -> names.get(k) + "|" + Objects.requireNonNull(ids.get(k)))
        .collect(Collectors.toSet());
  }

  /** The document that the search row fill and the Elasticsearch reindex build for a dataset. */
  private static DatasetTerm document(LoadedCorpus loaded, int alias) {
    Integer datasetId = loaded.datasetIds().get(alias);
    return jdbi.withHandle(h -> DatasetDocumentBuilder.buildDocuments(h, List.of(datasetId)))
        .getFirst();
  }

  /** The alias of the branded study's dataset with this participant count. */
  private static int brandedDataset(int participantCount) {
    return CORPUS.datasets().stream()
        .filter(d -> SearchCorpusCore.STUDY_BROAD.equals(d.studyKey()))
        .filter(d -> Integer.valueOf(participantCount).equals(d.participantCount()))
        .findFirst()
        .orElseThrow()
        .alias();
  }

  private static final int IN_RANGE = 1000;
  private static final int OUT_OF_RANGE = 50;

  @Test
  void writesTheStudyDataTypesAndDataTags() {
    LoadedCorpus loaded = load(CORPUS);

    StudyTerm study = document(loaded, brandedDataset(IN_RANGE)).getStudy();
    assertEquals(List.of("WGS"), study.getDataTypes());
    assertEquals(List.of(SearchCorpusCore.BROAD_INSTITUTE), study.getData().get("tags"));
  }

  @Test
  void writesTheParticipantCount() {
    LoadedCorpus loaded = load(CORPUS);

    assertEquals(IN_RANGE, document(loaded, brandedDataset(IN_RANGE)).getParticipantCount());
    assertNull(document(loaded, SearchCorpusCore.FIRST_ALIAS).getParticipantCount());
  }

  @Test
  void writesTheDataUseOfADataset() {
    LoadedCorpus loaded = load(CORPUS);

    DataUseSummary modified = document(loaded, brandedDataset(OUT_OF_RANGE)).getDataUse();
    assertEquals(List.of("GRU"), modified.getPrimary().stream().map(DataUseTerm::getCode).toList());
    assertEquals(
        List.of("NPU"), modified.getSecondary().stream().map(DataUseTerm::getCode).toList());
    DataUseSummary plain = document(loaded, SearchCorpusCore.FIRST_ALIAS).getDataUse();
    assertTrue(plain.getSecondary() == null || plain.getSecondary().isEmpty());
  }

  @Test
  void writesTheDacName() {
    LoadedCorpus loaded = load(CORPUS);

    assertEquals("Broad DAC", document(loaded, brandedDataset(IN_RANGE)).getDac().dacName());
  }

  @Test
  void writesTheDacAutomationRules() {
    LoadedCorpus loaded = load(CORPUS);

    assertEquals(
        List.of("Broad DAC|GRU_V1"),
        rows(
            """
            SELECT dac.name, r.rule FROM dac_rule_settings s
            JOIN dac ON dac.dac_id = s.dac_id
            JOIN dac_automation_rules r ON r.id = s.rule_id
            """));
    // The rule makes the unmodified general research use dataset eligible, and not the other.
    assertEquals(
        Boolean.TRUE, document(loaded, brandedDataset(IN_RANGE)).getInstantApprovalEligible());
    assertEquals(
        Boolean.FALSE, document(loaded, brandedDataset(OUT_OF_RANGE)).getInstantApprovalEligible());
  }

  @Test
  void writesTheInstitutionName() {
    SearchCorpus named =
        new SearchCorpus(
            CORPUS.users(),
            CORPUS.dacs(),
            CORPUS.studies(),
            CORPUS.datasets(),
            CORPUS.assets(),
            CORPUS.dars(),
            SearchCorpusCore.BROAD_INSTITUTE);
    LoadedCorpus loaded = load(named);

    assertEquals(
        SearchCorpusCore.BROAD_INSTITUTE,
        document(loaded, SearchCorpusCore.FIRST_ALIAS).getSubmitter().institution().name());
  }
}
