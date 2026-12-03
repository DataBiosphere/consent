package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * The search document table of DT-4502. The changeset only creates the table: the application
 * builds and writes the rows, and DT-4516 adds the text search column. So these tests show that the
 * table has the agreed columns, that it starts with no rows on an empty and on a populated
 * database, and that it accepts the rows the application will write.
 */
class DatasetSearchDocumentMigrationTest extends MigrationTestHelper {

  private static final String CHANGELOG =
      "changesets/changelog-consent-2026-12-02-dataset-search-document.xml";
  private static final String TABLE = "dataset_search_document";

  @Override
  protected String changelog() {
    return CHANGELOG;
  }

  @Override
  protected void createPreMigrationSchema() throws SQLException {
    execute("CREATE TABLE dac (dac_id bigserial PRIMARY KEY, name text, deleted boolean)");
    execute(
        "CREATE TABLE dataset (dataset_id bigserial PRIMARY KEY, name text, "
            + "dac_id bigint REFERENCES dac (dac_id))");
  }

  @Test
  void migrationCreatesTheAgreedColumns() throws Exception {
    update();

    Map<String, String> expected = new LinkedHashMap<>();
    expected.put("dataset_id", "bigint NOT NULL");
    expected.put("document", "jsonb NOT NULL");
    expected.put("access_management", "text NULL");
    expected.put("data_use_codes", "text[] NULL");
    expected.put("data_use_modifier_codes", "text[] NULL");
    expected.put("data_types", "text[] NULL");
    expected.put("dac_id", "bigint NULL");
    expected.put("participant_count", "integer NULL");
    expected.put("so_approval_model", "text NULL");
    expected.put("instant_approval", "boolean NULL");
    expected.put("create_date", "timestamp with time zone NOT NULL");
    expected.put("update_date", "timestamp with time zone NOT NULL");
    assertEquals(expected, columns());
    assertTrue(
        queryBoolean(
            "SELECT EXISTS (SELECT 1 FROM pg_constraint "
                + "WHERE conrelid = ?::regclass AND contype = 'p' "
                + "AND pg_get_constraintdef(oid) = 'PRIMARY KEY (dataset_id)')",
            TABLE));
    assertEquals(
        2,
        queryLong(
            "SELECT count(*) FROM pg_attrdef d JOIN pg_attribute a "
                + "ON a.attrelid = d.adrelid AND a.attnum = d.adnum "
                + "WHERE d.adrelid = ?::regclass AND a.attname IN ('create_date', 'update_date') "
                + "AND pg_get_expr(d.adbin, d.adrelid) = 'now()'",
            TABLE));
  }

  @Test
  void migrationOnAnEmptyDatabaseCreatesAnEmptyTable() throws Exception {
    update();

    assertEquals(0, queryLong("SELECT count(*) FROM " + TABLE));
  }

  @Test
  void migrationOnAPopulatedDatabaseAddsNoRowsAndKeepsTheDatasets() throws Exception {
    execute("INSERT INTO dataset (name) VALUES ('one'), ('two'), ('three')");

    update();

    assertEquals(0, queryLong("SELECT count(*) FROM " + TABLE));
    assertEquals(3, queryLong("SELECT count(*) FROM dataset"));
  }

  @Test
  void tableAcceptsADocumentWithEachTypedField() throws Exception {
    update();
    long datasetId = insertDataset();

    execute(
        "INSERT INTO "
            + TABLE
            + " (dataset_id, document, access_management, data_use_codes,"
            + " data_use_modifier_codes, data_types, dac_id, participant_count,"
            + " so_approval_model, instant_approval) VALUES ("
            + datasetId
            + ", '{\"datasetName\": \"one\"}', 'controlled', '{gru,hmb}', '{npu,rs-g}',"
            + " '{wgs,rna}', "
            + insertDac()
            + ", 120, 'DEFAULT', true)");

    assertEquals(
        "one",
        queryObject(
            "SELECT document ->> 'datasetName' FROM " + TABLE + " WHERE dataset_id = ?",
            datasetId));
    assertTrue(
        queryBoolean(
            "SELECT data_use_codes && ARRAY[lower('HMB')] AND data_types && ARRAY[lower('RNA')] "
                + "AND participant_count BETWEEN 100 AND 200 FROM "
                + TABLE
                + " WHERE dataset_id = ?",
            datasetId));
    assertNotNull(queryObject("SELECT create_date FROM " + TABLE));
    assertNotNull(queryObject("SELECT update_date FROM " + TABLE));
  }

  @Test
  void tableAcceptsADocumentWithNoTypedField() throws Exception {
    update();
    long datasetId = insertDataset();

    execute("INSERT INTO " + TABLE + " (dataset_id, document) VALUES (" + datasetId + ", '{}')");

    assertNull(queryObject("SELECT instant_approval FROM " + TABLE));
  }

  @Test
  void tableRefusesARowWithNoDocument() throws Exception {
    update();
    long datasetId = insertDataset();

    assertThrows(
        SQLException.class,
        () -> execute("INSERT INTO " + TABLE + " (dataset_id) VALUES (" + datasetId + ")"));
  }

  @Test
  void tableRefusesASecondRowForOneDataset() throws Exception {
    update();
    long datasetId = insertDataset();
    String insert =
        "INSERT INTO " + TABLE + " (dataset_id, document) VALUES (" + datasetId + ", '{}')";
    execute(insert);

    assertThrows(SQLException.class, () -> execute(insert));
  }

  @Test
  void tableRefusesARowForADatasetThatDoesNotExist() throws Exception {
    update();

    assertThrows(
        SQLException.class,
        () -> execute("INSERT INTO " + TABLE + " (dataset_id, document) VALUES (999, '{}')"));
  }

  @Test
  void deleteOfADatasetRemovesItsRow() throws Exception {
    update();
    long datasetId = insertDataset();
    execute("INSERT INTO " + TABLE + " (dataset_id, document) VALUES (" + datasetId + ", '{}')");

    execute("DELETE FROM dataset WHERE dataset_id = " + datasetId);

    assertEquals(0, queryLong("SELECT count(*) FROM " + TABLE));
  }

  @Test
  void tableRefusesARowForADacThatDoesNotExist() throws Exception {
    update();
    long datasetId = insertDataset();

    assertThrows(
        SQLException.class,
        () ->
            execute(
                "INSERT INTO "
                    + TABLE
                    + " (dataset_id, document, dac_id) VALUES ("
                    + datasetId
                    + ", '{}', 999)"));
  }

  @Test
  void softDeleteOfADacAsTheApplicationDoesItLeavesTheDacId() throws Exception {
    update();
    long dacId = insertDac();
    long datasetId =
        queryLong(
            "INSERT INTO dataset (name, dac_id) VALUES ('one', ?) RETURNING dataset_id", dacId);
    execute(
        "INSERT INTO "
            + TABLE
            + " (dataset_id, document, dac_id) VALUES ("
            + datasetId
            + ", '{}', "
            + dacId
            + ")");

    // DacServiceDAO.deleteDacAndRemoveDaaAssociation and DacDAO.deleteDac.
    execute("UPDATE dataset SET dac_id = null WHERE dac_id = " + dacId);
    execute("UPDATE dac SET deleted = true WHERE dac_id = " + dacId);

    // The foreign key does not act: the code that deletes a DAC must update the row.
    assertEquals(dacId, queryLong("SELECT dac_id FROM " + TABLE));
  }

  @Test
  void hardDeleteOfADacClearsTheDacIdAndKeepsTheRow() throws Exception {
    update();
    long datasetId = insertDataset();
    long dacId = insertDac();
    execute(
        "INSERT INTO "
            + TABLE
            + " (dataset_id, document, dac_id) VALUES ("
            + datasetId
            + ", '{}', "
            + dacId
            + ")");

    execute("DELETE FROM dac WHERE dac_id = " + dacId);

    assertEquals(1, queryLong("SELECT count(*) FROM " + TABLE));
    assertNull(queryObject("SELECT dac_id FROM " + TABLE));
  }

  @Test
  void rollbackDropsTheTableAndKeepsTheDatasets() throws Exception {
    insertDataset();
    update();

    rollback();

    assertFalse(queryBoolean("SELECT to_regclass(?) IS NOT NULL", TABLE));
    assertEquals(1, queryLong("SELECT count(*) FROM dataset"));
  }

  private long insertDataset() throws SQLException {
    return queryLong("INSERT INTO dataset (name) VALUES ('one') RETURNING dataset_id");
  }

  private long insertDac() throws SQLException {
    return queryLong("INSERT INTO dac (name) VALUES ('dac') RETURNING dac_id");
  }

  /** Each column in table order, as "type NULL" or "type NOT NULL". */
  private Map<String, String> columns() throws SQLException {
    Map<String, String> columns = new LinkedHashMap<>();
    try (Connection connection = connection();
        PreparedStatement statement =
            connection.prepareStatement(
                "SELECT attname, format_type(atttypid, atttypmod), attnotnull "
                    + "FROM pg_attribute WHERE attrelid = ?::regclass "
                    + "AND attnum > 0 AND NOT attisdropped ORDER BY attnum")) {
      statement.setString(1, TABLE);
      try (ResultSet resultSet = statement.executeQuery()) {
        while (resultSet.next()) {
          columns.put(
              resultSet.getString(1),
              resultSet.getString(2) + (resultSet.getBoolean(3) ? " NOT NULL" : " NULL"));
        }
      }
    }
    return columns;
  }
}
