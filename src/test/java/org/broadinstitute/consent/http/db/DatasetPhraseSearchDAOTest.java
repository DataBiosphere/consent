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
import org.broadinstitute.consent.http.db.DatasetPhraseSearchDAO.PhraseSearch;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DatasetPhraseSearchDAOTest extends MigrationTestHelper {

  private DatasetPhraseSearchDAO dao;

  @Override
  protected String changelog() {
    return "changesets/changelog-consent-2026-12-15-dataset-phrase-prefix.xml";
  }

  @Override
  protected void createPreMigrationSchema() throws SQLException {
    execute("CREATE TABLE dataset_search_document (dataset_id int PRIMARY KEY, document jsonb)");
  }

  @BeforeEach
  void setUp() throws Exception {
    update();
    Jdbi jdbi = Jdbi.create(MigrationTestHelper::connection).installPlugin(new SqlObjectPlugin());
    jdbi.registerArrayType(Integer.class, "integer");
    jdbi.registerArrayType(String.class, "text");
    dao = jdbi.onDemand(DatasetPhraseSearchDAO.class);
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
        dao.findMatchingDatasetIds(new PhraseSearch(List.of(3, 1, 2), FULL, "renal car")));
    assertEquals(
        List.of(), dao.findMatchingDatasetIds(new PhraseSearch(List.of(), FULL, "renal car")));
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
  void rollsBackThePhraseFunctions() throws Exception {
    rollback();
    assertNull(queryObject("SELECT to_regprocedure('dataset_phrase_prefix_query(text)')"));
    assertNull(queryObject("SELECT to_regprocedure('dataset_phrase_search_text(text)')"));
  }

  private List<Integer> match(DatasetRowClass rowClass, String text) {
    return dao.findMatchingDatasetIds(new PhraseSearch(List.of(1, 2), rowClass, text));
  }

  private static void insert(int datasetId, String document) throws SQLException {
    try (Connection connection = connection();
        PreparedStatement statement =
            connection.prepareStatement(
                "INSERT INTO dataset_search_document VALUES (?, ?::jsonb)")) {
      statement.setInt(1, datasetId);
      statement.setString(2, document);
      statement.executeUpdate();
    }
  }
}
