package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class StudySearchTextMigrationTest extends MigrationTestHelper {

  @Override
  protected String changelog() {
    return "changesets/changelog-consent-2026-12-16-study-search-text.xml";
  }

  @Override
  protected void createPreMigrationSchema() {
    // The migration needs no table that exists before it.
  }

  @Test
  void addsTheIndexedTablesAndTheRollbackDropsThem() throws Exception {
    String indexes = "SELECT count(*) FROM pg_indexes WHERE tablename LIKE 'study_search%'";
    update();
    assertEquals(3, queryLong(indexes));

    rollback();
    assertEquals(0, queryLong(indexes));
  }
}
