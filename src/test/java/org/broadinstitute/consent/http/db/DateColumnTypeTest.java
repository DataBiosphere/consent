package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The full changelog gives no {@code timestamp without time zone} columns (DT-4452, DT-4462). A new
 * changeset that adds one fails this test. Use {@code timestamptz} for a new date column.
 */
class DateColumnTypeTest extends DAOTestHelper {

  /** Liquibase creates its own tables with timestamp columns. */
  @Test
  void testNoTimestampWithoutTimeZoneColumns() {
    List<String> columns =
        jdbi.withHandle(
            h ->
                h.createQuery(
                        """
                        SELECT table_name || '.' || column_name FROM information_schema.columns
                        WHERE table_schema = current_schema()
                          AND data_type = 'timestamp without time zone'
                          AND table_name NOT IN ('databasechangelog', 'databasechangeloglock')
                        ORDER BY 1
                        """)
                    .mapTo(String.class)
                    .list());
    assertEquals(List.of(), columns);
  }
}
