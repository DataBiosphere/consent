package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class DatasetSearchTextMigrationTest extends MigrationTestHelper {

  @Override
  protected String changelog() {
    return "changesets/changelog-consent-2026-12-16-dataset-search-text.xml";
  }

  @Override
  protected void createPreMigrationSchema() throws SQLException {
    execute("CREATE TABLE dataset_search_document (dataset_id bigint PRIMARY KEY, document jsonb)");
    execute("INSERT INTO dataset_search_document VALUES (1, '{\"datasetName\": \"renal\"}')");
  }

  @Test
  void startsEmptyAndDropsTheTextWithItsDocument() throws Exception {
    update();
    assertEquals(0, queryLong("SELECT count(*) FROM dataset_search_text"));
    assertEquals(
        1,
        queryLong(
            "SELECT count(*) FROM pg_indexes WHERE tablename = 'dataset_search_text' "
                + "AND indexdef LIKE '%USING gin (search_vector)'"));

    execute("INSERT INTO dataset_search_text VALUES (1, 'datasetName', 'renal')");
    execute("DELETE FROM dataset_search_document");

    assertEquals(0, queryLong("SELECT count(*) FROM dataset_search_text"));
  }

  @Test
  void rollbackDropsTheTextAndKeepsTheDocuments() throws Exception {
    update();
    assertNotNull(queryObject("SELECT to_regclass('dataset_search_text')"));

    rollback();

    assertNull(queryObject("SELECT to_regclass('dataset_search_text')"));
    assertEquals(1, queryLong("SELECT count(*) FROM dataset_search_document"));
  }
}
