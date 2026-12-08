package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.LockedDataset;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.SearchRow;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DatasetSearchDocumentDAOTest extends DAOTestHelper {

  private Integer userId;
  private Integer first;
  private Integer second;

  @BeforeEach
  void setUp() {
    userId = createUser().getUserId();
    first = datasetDAO.insertDataset("first", userId, null, null, null);
    second = datasetDAO.insertDataset("second", userId, null, null, null);
  }

  private <T> T inTransaction(Function<DatasetSearchDocumentDAO, T> work) {
    return jdbi.inTransaction(h -> work.apply(h.attach(DatasetSearchDocumentDAO.class)));
  }

  private List<Integer> published() {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    """
                    SELECT dataset_id FROM dataset
                    WHERE dataset_id IN (:first, :second) AND indexed_date IS NOT NULL
                    ORDER BY dataset_id
                    """)
                .bind("first", first)
                .bind("second", second)
                .mapTo(Integer.class)
                .list());
  }

  private Map<String, Object> row(Integer datasetId) {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    """
                    SELECT document ->> 'name' AS name, array_to_string(data_types, ',') AS types,
                           array_to_string(data_use_codes, ',') AS codes,
                           array_to_string(data_use_modifier_codes, ',') AS modifiers,
                           update_date
                    FROM dataset_search_document WHERE dataset_id = :id
                    """)
                .bind("id", datasetId)
                .mapToMap()
                .findOne()
                .orElse(null));
  }

  private static SearchRow searchRow(Integer datasetId, String name, List<String> dataTypes) {
    return new SearchRow(
        datasetId,
        "{\"name\": \"%s\"}".formatted(name),
        "open",
        List.of("GRU"),
        List.of("NMDS", "Pub"),
        dataTypes,
        null,
        10,
        "PRE_AUTHORIZED",
        false);
  }

  @Test
  void locksTheDatasetsThatExistInIdOrderWithTheirState() {
    executeSql("UPDATE dataset SET indexed_date = now() WHERE dataset_id = %d".formatted(second));

    List<LockedDataset> locked =
        inTransaction(dao -> dao.lockDatasets(List.of(second, Integer.MAX_VALUE, first)));

    assertEquals(List.of(first, second), locked.stream().map(LockedDataset::datasetId).toList());
    assertEquals(List.of(false, true), locked.stream().map(LockedDataset::published).toList());
    assertEquals(List.of("first", "second"), locked.stream().map(LockedDataset::name).toList());
  }

  @Test
  void setsAndClearsTheIndexedDate() {
    inTransaction(
        dao -> {
          dao.setIndexedDate(List.of(first, second));
          return null;
        });
    assertEquals(List.of(first, second), published());

    inTransaction(
        dao -> {
          dao.clearIndexedDate(List.of(first));
          return null;
        });
    assertEquals(List.of(second), published());
  }

  @Test
  void writesARowAndReplacesItOnTheNextWrite() {
    inTransaction(
        dao -> {
          dao.writeRows(List.of(searchRow(first, "old", Arrays.asList("WGS", null, "Genomic"))));
          return null;
        });
    assertEquals("wgs,genomic", row(first).get("types"));
    assertEquals("gru", row(first).get("codes"));
    assertEquals("nmds,pub", row(first).get("modifiers"));
    Object created = row(first).get("update_date");

    inTransaction(
        dao -> {
          dao.writeRows(List.of(searchRow(first, "new", null)));
          return null;
        });

    assertEquals("new", row(first).get("name"));
    assertNull(row(first).get("types"));
    assertNotEquals(created, row(first).get("update_date"));
  }

  @Test
  void deletesTheRows() {
    inTransaction(
        dao -> {
          dao.writeRows(List.of(searchRow(first, "a", null), searchRow(second, "b", null)));
          dao.deleteRows(List.of(first));
          return null;
        });

    assertNull(row(first));
    assertEquals("b", row(second).get("name"));
  }

  @Test
  void shareLocksTheDacsThatExist() {
    Integer dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", userId);

    assertEquals(
        List.of(dacId), inTransaction(dao -> dao.lockDacs(List.of(Integer.MAX_VALUE, dacId))));
  }

  /** Runs the lock in one transaction and asserts that the statement waits for it in another. */
  private void assertBlocks(Consumer<DatasetSearchDocumentDAO> lock, String statement) {
    try (Handle holder = jdbi.open();
        Handle other = jdbi.open()) {
      holder.begin();
      lock.accept(holder.attach(DatasetSearchDocumentDAO.class));

      other.begin();
      other.execute("SET LOCAL lock_timeout = '100ms'");
      assertThrows(UnableToExecuteStatementException.class, () -> other.execute(statement));
      other.rollback();
      holder.rollback();
    }
  }

  @Test
  void theDatasetLockMakesAnUpdateOfTheDatasetWait() {
    assertBlocks(
        dao -> dao.lockDatasets(List.of(first)),
        "UPDATE dataset SET name = 'changed' WHERE dataset_id = %d".formatted(first));
  }

  @Test
  void theDacShareLockMakesALockForAnUpdateOfTheDacWait() {
    Integer dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", userId);

    assertBlocks(
        dao -> dao.lockDacs(List.of(dacId)),
        "SELECT 1 FROM dac WHERE dac_id = %d FOR NO KEY UPDATE".formatted(dacId));
  }
}
