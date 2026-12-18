package org.broadinstitute.consent.http.db;

import static org.broadinstitute.consent.http.service.search.DatasetRowClass.DAC_MEMBER_ONLY;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.DATASET_CREATOR_ONLY;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.FULL;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.SUBMITTED_DAR_ONLY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.broadinstitute.consent.http.db.DatasetPhraseSearchDAO.PhraseSearch;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DatasetPhraseSearchDAOTest extends MigrationTestHelper {

  private static final int ANY_PREFIX = 1;

  private DatasetPhraseSearchDAO dao;
  private static DatasetSearchDocumentDAO documentDAO;

  @Override
  protected String changelog() {
    return "changesets/changelog-consent-2026-12-15-dataset-phrase-prefix.xml";
  }

  @Override
  protected void createPreMigrationSchema() throws SQLException {
    execute("CREATE TABLE dataset_search_document (dataset_id int PRIMARY KEY, document jsonb)");
    execute("CREATE TABLE dataset (dataset_id int PRIMARY KEY, study_id int)");
  }

  @BeforeEach
  void setUp() throws Exception {
    update("changesets/changelog-consent-2026-12-16-dataset-search-text.xml");
    update("changesets/changelog-consent-2026-12-16-study-search-text.xml");
    update();
    update("changesets/changelog-consent-2026-12-18-dataset-phrase-min-prefix.xml");
    Jdbi jdbi = Jdbi.create(MigrationTestHelper::connection).installPlugin(new SqlObjectPlugin());
    jdbi.registerArrayType(Integer.class, "integer");
    jdbi.registerArrayType(String.class, "text");
    dao = jdbi.onDemand(DatasetPhraseSearchDAO.class);
    documentDAO = jdbi.onDemand(DatasetSearchDocumentDAO.class);
    insert(
        1,
        """
        {
          "datasetName": "renal carcinoma",
          "datasetIdentifier": "DUOS-000123",
          "dataUse": {"primary": [{"code": "GRU"}]},
          "study": {
            "piName": "Example Investigator Jóse",
            "dataCustodianEmail": ["researcher@example.org"],
            "data": {"tags": ["first tag", "second tag"], "hiddenKey": "restricted token"},
            "assets": {
              "models": [
                {"name": "prediction", "url": "https://example.org/studies", "hiddenKey": "private"},
                {"description": "pipeline"},
                {"name": {"internal": "malformed secret"}}
              ]
            }
          }
        }
        """);
    insert(
        2,
        """
        {"datasetName":"renal", "study":{"studyName":"carcinoma"}}
        """);
    insert(
        3,
        """
        {"datasetName":"renal carcinoma"}
        """);
  }

  @Test
  void matchesOnlyTheFinalWordAsAPrefix() {
    assertEquals(List.of(1), match(FULL, "RENAL car"));
    assertEquals(List.of(), match(FULL, "rena car"));
    assertEquals(List.of(), match(FULL, "carcinoma renal"));
    assertEquals(
        List.of(1, 3),
        dao.findMatchingDatasetIds(
            new PhraseSearch(List.of(3, 1, 2), FULL, "renal car", ANY_PREFIX)));
    assertEquals(
        List.of(),
        dao.findMatchingDatasetIds(new PhraseSearch(List.of(), FULL, "renal car", ANY_PREFIX)));
  }

  @Test
  void matchesAShortLastWordOnlyAsAWholeWord() throws SQLException {
    insert(4, "{\"datasetName\":\"renal ca\"}");

    assertEquals(List.of(4), matchWithMinPrefix(3, "RENAL CA"));
    assertEquals(List.of(1), matchWithMinPrefix(3, "renal car"));
    assertEquals(List.of(1, 4), matchWithMinPrefix(2, "renal ca"));
    assertEquals(List.of(), matchWithMinPrefix(3, "renal c"));
    assertEquals(List.of(), matchWithMinPrefix(3, "& (!"));
  }

  @Test
  void measuresTheLastLexemeNotTheTypedLastWord() throws SQLException {
    // The parser splits 2e5ce into 2e5 and ce, and a short prefix is the slow search.
    insert(4, "{\"datasetName\":\"sample 2e5cells\"}");

    assertEquals(List.of(), matchWithMinPrefix(3, "sample 2e5ce"));
    assertEquals(List.of(4), matchWithMinPrefix(2, "sample 2e5ce"));
    assertEquals(List.of(4), matchWithMinPrefix(3, "sample 2e5cel"));
  }

  @Test
  void handlesIdentifiersUrlsAndQueryPunctuation() {
    assertEquals(List.of(1), match(FULL, "DUOS-000"));
    assertEquals(List.of(1), match(FULL, "researcher@example.or"));
    assertEquals(List.of(1), match(FULL, "https://example.org/stud"));
    assertEquals(List.of(1), match(FULL, "renal & (car"));
    assertEquals(List.of(1), match(FULL, "renal\0car"));
    assertEquals(List.of(), match(FULL, "& (!"));
    assertEquals(List.of(), match(FULL, ""));
    assertEquals(List.of(), match(FULL, null));
  }

  @Test
  void keepsEachFieldAndArrayValueSeparate() {
    assertEquals(List.of(1), match(FULL, "first ta"));
    assertEquals(List.of(), match(FULL, "tag second"));
    assertEquals(List.of(), match(FULL, "prediction pipeline"));
    assertEquals(List.of(), match(FULL, "restricted token"));
    assertEquals(List.of(), match(FULL, "private"));
    assertEquals(List.of(), match(FULL, "malformed secret"));
  }

  @Test
  void usesTheServerOwnedAllowlistForTheCallerRowClass() {
    assertEquals(List.of(1), match(FULL, "Example Investigator"));
    assertEquals(List.of(1), match(FULL, "Jo\u0301se"));
    assertEquals(List.of(), match(DAC_MEMBER_ONLY, "Example Investigator"));
    assertEquals(List.of(1), match(DAC_MEMBER_ONLY, "renal car"));
    assertEquals(List.of(1), match(FULL, "prediction"));
    assertEquals(List.of(), match(DATASET_CREATOR_ONLY, "prediction"));
    assertEquals(List.of(1), match(DATASET_CREATOR_ONLY, "renal car"));
    assertEquals(List.of(1), match(SUBMITTED_DAR_ONLY, "GRU"));
    assertEquals(List.of(), match(SUBMITTED_DAR_ONLY, "renal car"));
  }

  @Test
  void matchesNothingWhenAQueryWordIsTooLongToIndex() {
    // PostgreSQL 18.6 ignores a word of 2,047 bytes. Other versions keep it.
    assertEquals(List.of(), match(FULL, "renal " + "a".repeat(2047)));
    assertEquals(List.of(), match(FULL, "a".repeat(2047) + " renal"));
    // 1,365 bytes that grow to 2,047 in lowercase, which is an error on 18.6.
    assertEquals(List.of(), match(FULL, "renal " + "\u023A".repeat(682) + "a"));
    // 1,000 characters in all, within the request limit. The long words are 2,982 bytes, and 1,988
    // bytes that grow to 2,982 in lowercase.
    assertEquals(List.of(), match(FULL, "renal " + "\u6771".repeat(994)));
    assertEquals(List.of(), match(FULL, "renal " + "\u023A".repeat(994)));
  }

  @Test
  void matchesAQueryWordOfTheLongestAllowedLength() throws SQLException {
    String word = "a".repeat(2046);
    insert(4, "{\"datasetName\":\"renal %s\"}".formatted(word));
    assertEquals(
        List.of(4),
        dao.findMatchingDatasetIds(
            new PhraseSearch(List.of(1, 4), FULL, "renal " + word, ANY_PREFIX)));
  }

  @Test
  void searchesOnlyTheStartOfAVeryLongFieldValue() throws SQLException {
    // More than 1 MB of different words: the whole value is too long for a tsvector.
    String words =
        IntStream.range(0, 120_000).mapToObj(i -> "word" + i).collect(Collectors.joining(" "));
    insert(4, "{\"datasetName\":\"renal carcinoma %s last phrase\"}".formatted(words));
    assertEquals(
        List.of(1, 3, 4),
        dao.findMatchingDatasetIds(
            new PhraseSearch(List.of(1, 3, 4), FULL, "renal car", ANY_PREFIX)));
    assertEquals(
        List.of(),
        dao.findMatchingDatasetIds(new PhraseSearch(List.of(4), FULL, "last phrase", ANY_PREFIX)));
  }

  @Test
  void cutsALongFieldValueBeforeItIsNormalized() throws SQLException {
    // Normalizing the whole of a huge value fails, so the cut counts the characters as stored.
    insert(4, "{\"datasetName\":\"%srenal\"}".formatted(" ".repeat(199_995)));
    // 200,081 characters as stored, and about half of that after they are normalized.
    insert(
        5, "{\"datasetName\":\"%srenal\"}".formatted(("e\u0301".repeat(50) + " ").repeat(1_981)));
    assertEquals(
        List.of(4),
        dao.findMatchingDatasetIds(new PhraseSearch(List.of(4, 5), FULL, "renal", ANY_PREFIX)));
  }

  @Test
  void matchesAPhraseAtTheLastSearchedPosition() throws SQLException {
    // The phrase is words 16,382 and 16,383. The punctuation before them is not a word.
    insert(4, "{\"datasetName\":\"(%sy z\"}".formatted("x ".repeat(16_381)));
    assertEquals(
        List.of(4),
        dao.findMatchingDatasetIds(new PhraseSearch(List.of(4), FULL, "y z", ANY_PREFIX)));
    // Ordinary text of about 98,000 characters is searched to the same position.
    insert(5, "{\"datasetName\":\"%srenal carcinoma\"}".formatted("study ".repeat(16_381)));
    assertEquals(
        List.of(5),
        dao.findMatchingDatasetIds(new PhraseSearch(List.of(5), FULL, "renal car", ANY_PREFIX)));
    // Word 16,384 is not searched.
    insert(6, "{\"datasetName\":\"%sy z last\"}".formatted("x ".repeat(16_381)));
    assertEquals(
        List.of(),
        dao.findMatchingDatasetIds(new PhraseSearch(List.of(6), FULL, "last", ANY_PREFIX)));
  }

  @Test
  void rollsBackThePhraseFunctions() throws Exception {
    // A later changeset depends on these functions, and a rollback of all removes it first.
    execute("DROP FUNCTION dataset_phrase_query(text, integer)");
    rollback();
    assertNull(queryObject("SELECT to_regprocedure('dataset_phrase_prefix_query(text)')"));
    assertNull(queryObject("SELECT to_regprocedure('dataset_phrase_search_vector(text)')"));
    assertNull(queryObject("SELECT to_regprocedure('dataset_phrase_search_text(text)')"));
  }

  private List<Integer> match(DatasetRowClass rowClass, String text) {
    return dao.findMatchingDatasetIds(new PhraseSearch(List.of(1, 2), rowClass, text, ANY_PREFIX));
  }

  private List<Integer> matchWithMinPrefix(int minPrefixLength, String text) {
    return dao.findMatchingDatasetIds(
        new PhraseSearch(List.of(1, 2, 4), FULL, text, minPrefixLength));
  }

  /** Each dataset is in its own study. The text is written as a publish writes it. */
  private static void insert(int datasetId, String document) throws SQLException {
    try (Connection connection = connection();
        PreparedStatement statement =
            connection.prepareStatement(
                "INSERT INTO dataset_search_document VALUES (?, ?::jsonb)")) {
      statement.setInt(1, datasetId);
      statement.setString(2, document);
      statement.executeUpdate();
    }
    try (Connection connection = connection();
        PreparedStatement statement =
            connection.prepareStatement("INSERT INTO dataset VALUES (?, ?)")) {
      statement.setInt(1, datasetId);
      statement.setInt(2, 100 + datasetId);
      statement.executeUpdate();
    }
    Map<Boolean, List<String>> paths =
        new PhraseSearch(List.of(), FULL, "", ANY_PREFIX)
            .fieldPaths().stream()
                .collect(Collectors.partitioningBy(path -> path.startsWith("study.")));
    documentDAO.writeSearchText(List.of(datasetId), paths.get(false));
    documentDAO.writeStudySearchText(List.of(datasetId), paths.get(true));
  }
}
