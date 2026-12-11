package org.broadinstitute.consent.http.searchcorpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.reflect.TypeToken;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.Publication;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.StudyRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusLoader.LoadedCorpus;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Reads the loaded rows back by natural key (email, DAC name, study name, alias) with SQL. */
class SearchCorpusLoaderTest extends DAOTestHelper {

  private static final SearchCorpus CORPUS = SearchCorpusCore.build();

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

    long plainRoles =
        CORPUS.users().stream()
            .flatMap(u -> u.roles().stream())
            .filter(r -> r != UserRoles.CHAIRPERSON && r != UserRoles.MEMBER)
            .count();
    long dacRoles =
        CORPUS.dacs().stream().mapToLong(d -> d.chairKeys().size() + d.memberKeys().size()).sum();
    assertEquals(CORPUS.users().size(), count("users"));
    assertEquals(plainRoles + dacRoles, count("user_role"));
    assertEquals(1, count("institution"));
    assertEquals(CORPUS.dacs().size(), count("dac"));
    assertEquals(CORPUS.studies().size(), count("study"));
    assertEquals(
        CORPUS.studies().stream().filter(s -> !s.custodianEmails().isEmpty()).count(),
        count("study_property"));
    assertEquals(CORPUS.datasets().size(), count("dataset"));
    assertEquals(
        CORPUS.datasets().stream().filter(d -> d.accessManagement() != null).count(),
        count("dataset_property"));
    assertEquals(0, count("dataset_search_document"));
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
              SearchCorpusLoader.DATA_USE),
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
        });
  }

  private static SearchCorpus withDataset(DatasetRow dataset) {
    List<DatasetRow> datasets = new ArrayList<>(CORPUS.datasets());
    datasets.add(dataset);
    return new SearchCorpus(CORPUS.users(), CORPUS.dacs(), CORPUS.studies(), datasets);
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
}
