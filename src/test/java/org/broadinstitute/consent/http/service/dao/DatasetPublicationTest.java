package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import jakarta.ws.rs.NotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.SearchRow;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DatasetPublicationTest extends DAOTestHelper {

  private User user;
  private Integer dacId;
  private Integer studyId;
  private Integer datasetId;

  /** An open dataset in a DAC, in a study with two data types, that is not published. */
  @BeforeEach
  void setUp() {
    user = createUser();
    dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    studyId =
        studyDAO.insertStudy(
            "study " + UUID.randomUUID(),
            "description",
            "pi",
            null,
            List.of("Genomic", "Clinical"),
            true,
            user.getUserId(),
            UUID.randomUUID());
    datasetId =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(),
            user.getUserId(),
            null,
            "{\"generalUse\": true, \"population\": true}",
            dacId);
    datasetDAO.updateStudyId(datasetId, studyId);
    executeSql(
        """
        INSERT INTO dataset_property (dataset_id, property_key, schema_property, property_value,
            property_type, create_date)
        VALUES (%d, 1, 'accessManagement', 'open', 'String', NOW())
        """
            .formatted(datasetId));
  }

  private List<Integer> publish(List<Integer> ids) {
    return jdbi.inTransaction(h -> DatasetPublication.publish(h, user.getUserId(), ids));
  }

  private List<Integer> refresh(List<Integer> ids) {
    return jdbi.inTransaction(h -> DatasetPublication.refresh(h, ids));
  }

  private List<Integer> remove(List<Integer> ids) {
    return jdbi.inTransaction(h -> DatasetPublication.remove(h, user.getUserId(), ids));
  }

  private Map<String, Object> row() {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    """
                    SELECT document::text AS document, access_management,
                           array_to_string(data_use_codes, ',') AS data_use_codes,
                           array_to_string(data_use_modifier_codes, ',') AS modifier_codes,
                           array_to_string(data_types, ',') AS data_types, dac_id,
                           so_approval_model, instant_approval, update_date
                    FROM dataset_search_document WHERE dataset_id = :id
                    """)
                .bind("id", datasetId)
                .mapToMap()
                .findOne()
                .orElse(null));
  }

  private Instant indexedDate() {
    return jdbi.withHandle(
        h ->
            h.createQuery("SELECT indexed_date FROM dataset WHERE dataset_id = :id")
                .bind("id", datasetId)
                .mapTo(Instant.class)
                .one());
  }

  private List<String> audits() {
    return datasetDAO.findAuditsByDatasetId(datasetId).stream()
        .map(a -> a.getAction())
        .filter(a -> a.equals("INDEXED") || a.equals("DEINDEXED"))
        .toList();
  }

  @Test
  void publishSetsTheDateAndWritesTheRowAndOneAuditRow() {
    assertEquals(List.of(datasetId), publish(List.of(datasetId)));

    assertNotNull(indexedDate());
    assertEquals(List.of("INDEXED"), audits());
    Map<String, Object> row = row();
    assertEquals("open", row.get("access_management"));
    assertEquals("gru", row.get("data_use_codes"));
    assertEquals("pop", row.get("modifier_codes"));
    assertEquals("genomic,clinical", row.get("data_types"));
    assertEquals(dacId.longValue(), row.get("dac_id"));
    assertEquals("PRE_AUTHORIZED", row.get("so_approval_model"));
    assertEquals(false, row.get("instant_approval"));
    assertTrue(row.get("document").toString().contains("\"datasetId\": " + datasetId));
  }

  @Test
  void aSecondPublishBuildsTheRowAgainWithoutASecondAuditRow() {
    publish(List.of(datasetId));
    Instant firstDate = indexedDate();
    Object firstUpdate = row().get("update_date");
    datasetDAO.updateDatasetName(datasetId, "renamed");

    publish(List.of(datasetId));

    assertEquals(firstDate, indexedDate());
    assertEquals(List.of("INDEXED"), audits());
    assertTrue(row().get("document").toString().contains("renamed"));
    assertNotEquals(firstUpdate, row().get("update_date"));
  }

  @Test
  void refreshWritesNothingForADatasetThatIsNotPublished() {
    assertEquals(List.of(), refresh(List.of(datasetId)));

    assertNull(row());
    assertNull(indexedDate());
  }

  @Test
  void refreshBuildsThePublishedRowAgain() {
    publish(List.of(datasetId));
    datasetDAO.updateDatasetName(datasetId, "renamed");

    assertEquals(List.of(datasetId), refresh(List.of(datasetId)));

    assertTrue(row().get("document").toString().contains("renamed"));
    assertEquals(List.of("INDEXED"), audits());
  }

  @Test
  void removeDeletesTheRowClearsTheDateAndAuditsOnce() {
    publish(List.of(datasetId));

    assertEquals(List.of(datasetId), remove(List.of(datasetId)));
    remove(List.of(datasetId));

    assertNull(row());
    assertNull(indexedDate());
    assertEquals(List.of("INDEXED", "DEINDEXED"), audits());
  }

  @Test
  void refreshAfterARemovalDoesNotPublishAgain() {
    publish(List.of(datasetId));
    remove(List.of(datasetId));

    assertEquals(List.of(), refresh(List.of(datasetId)));

    assertNull(row());
    assertNull(indexedDate());
  }

  @Test
  void theOperationsLeaveTheElasticsearchConfirmation() {
    executeSql(
        "UPDATE dataset SET index_confirmed_date = now() WHERE dataset_id = %d"
            .formatted(datasetId));

    publish(List.of(datasetId));
    remove(List.of(datasetId));

    assertNotNull(
        jdbi.withHandle(
            h ->
                h.createQuery("SELECT index_confirmed_date FROM dataset WHERE dataset_id = :id")
                    .bind("id", datasetId)
                    .mapTo(Instant.class)
                    .one()));
  }

  @Test
  void aRolledBackPublishLeavesNothing() {
    List<Integer> ids = List.of(datasetId);
    assertThrows(
        IllegalStateException.class,
        () ->
            jdbi.useTransaction(
                h -> {
                  DatasetPublication.publish(h, user.getUserId(), ids);
                  throw new IllegalStateException("the data change failed");
                }));

    assertNull(row());
    assertNull(indexedDate());
    assertEquals(List.of(), audits());
  }

  @Test
  void skipsAnIdWithNoDatasetAndAcceptsNoIds() {
    assertEquals(List.of(datasetId), publish(List.of(datasetId, Integer.MAX_VALUE)));
    assertEquals(List.of(), publish(List.of()));
    assertEquals(List.of(), refresh(List.of()));
    assertEquals(List.of(), remove(List.of(Integer.MAX_VALUE)));
  }

  @Test
  void aSecondWriterWaitsForThePublishAndWritesNoSecondAuditRow() {
    try (Handle first = jdbi.open();
        Handle second = jdbi.open()) {
      first.begin();
      DatasetPublication.publish(first, user.getUserId(), List.of(datasetId));

      second.begin();
      second.execute("SET LOCAL lock_timeout = '100ms'");
      List<Integer> ids = List.of(datasetId);
      Integer userId = user.getUserId();
      assertThrows(
          UnableToExecuteStatementException.class,
          () -> DatasetPublication.publish(second, userId, ids));
      second.rollback();

      first.commit();
      second.begin();
      DatasetPublication.publish(second, userId, ids);
      second.commit();
    }

    assertEquals(List.of("INDEXED"), audits());
  }

  @Test
  void aRefreshHoldsTheDatasetLockUntilItsTransactionEnds() {
    publish(List.of(datasetId));
    try (Handle refresher = jdbi.open();
        Handle other = jdbi.open()) {
      refresher.begin();
      DatasetPublication.refresh(refresher, List.of(datasetId));

      other.begin();
      other.execute("SET LOCAL lock_timeout = '100ms'");
      DatasetSearchDocumentDAO dao = other.attach(DatasetSearchDocumentDAO.class);
      List<Integer> ids = List.of(datasetId);
      assertThrows(UnableToExecuteStatementException.class, () -> dao.lockDatasets(ids));
      other.rollback();
      refresher.rollback();
    }
  }

  @Test
  void theDacShareLockMakesARuleChangeWait() {
    try (Handle writer = jdbi.open();
        Handle toggle = jdbi.open()) {
      writer.begin();
      DatasetPublication.lockDacs(writer, List.of(dacId));

      toggle.begin();
      toggle.execute("SET LOCAL lock_timeout = '100ms'");
      assertThrows(
          UnableToExecuteStatementException.class,
          () -> toggle.execute("SELECT 1 FROM dac WHERE dac_id = ? FOR NO KEY UPDATE", dacId));
      toggle.rollback();
      writer.rollback();
    }
  }

  @Test
  void lockDacsTouchesNothingWithoutDacs() {
    Handle handle = mock(Handle.class);

    DatasetPublication.lockDacs(handle, List.of());

    verifyNoInteractions(handle);
  }

  @Test
  void toRowLeavesTheTypedColumnsEmptyForADocumentWithoutThem() {
    DatasetTerm term = new DatasetTerm();
    term.setDatasetId(datasetId);

    SearchRow row = DatasetPublication.toRow(term);

    assertNull(row.dataUseCodes());
    assertNull(row.dataUseModifierCodes());
    assertNull(row.dataTypes());
    assertNull(row.soApprovalModel());
  }

  @Test
  void lockForWriteShareLocksThePropertyDacAndLocksTheDataset() {
    Integer propertyDacId =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    executeSql(
        """
        INSERT INTO dataset_property (dataset_id, property_key, schema_property, property_value,
            property_type, create_date)
        VALUES (%d, 1, 'dataAccessCommitteeId', '%d', 'Number', NOW())
        """
            .formatted(datasetId, propertyDacId));
    try (Handle writer = jdbi.open();
        Handle other = jdbi.open()) {
      writer.begin();
      DatasetPublication.lockForWrite(writer, List.of(datasetId));

      other.begin();
      other.execute("SET LOCAL lock_timeout = '100ms'");
      assertThrows(
          UnableToExecuteStatementException.class,
          () ->
              other.execute("SELECT 1 FROM dac WHERE dac_id = ? FOR NO KEY UPDATE", propertyDacId));
      other.rollback();
      other.begin();
      other.execute("SET LOCAL lock_timeout = '100ms'");
      DatasetSearchDocumentDAO dao = other.attach(DatasetSearchDocumentDAO.class);
      List<Integer> ids = List.of(datasetId);
      assertThrows(UnableToExecuteStatementException.class, () -> dao.lockDatasets(ids));
      other.rollback();
      writer.rollback();
    }
  }

  @Test
  void lockForWriteFailsWhenTheDacChangesBeforeTheDatasetLock() {
    Integer newDacId =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    List<Integer> ids = List.of(datasetId);
    CompletableFuture<Void> write;
    try (Handle mover = jdbi.open()) {
      mover.begin();
      mover.execute("UPDATE dataset SET dac_id = ? WHERE dataset_id = ?", newDacId, datasetId);
      write =
          CompletableFuture.runAsync(
              () -> jdbi.useTransaction(h -> DatasetPublication.lockForWrite(h, ids)));
      awaitABlockedSession(jdbi, mover);
      mover.commit();
    }

    ExecutionException e =
        assertThrows(ExecutionException.class, () -> write.get(10, TimeUnit.SECONDS));
    assertInstanceOf(ConsentConflictException.class, e.getCause());
  }

  @Test
  void lockForWriteTouchesNothingWithoutDatasets() {
    Handle handle = mock(Handle.class);

    DatasetPublication.lockForWrite(handle, List.of());

    verifyNoInteractions(handle);
  }

  @Test
  void lockForStudyWriteLocksTheDacsTheStudyAndItsDatasets() {
    Integer writtenDacId =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    try (Handle writer = jdbi.open();
        Handle other = jdbi.open()) {
      writer.begin();
      assertEquals(
          List.of(datasetId),
          DatasetPublication.lockForStudyWrite(writer, studyId, List.of(writtenDacId)));

      for (String lock :
          List.of(
              "SELECT 1 FROM dac WHERE dac_id = %d FOR NO KEY UPDATE".formatted(dacId),
              "SELECT 1 FROM dac WHERE dac_id = %d FOR NO KEY UPDATE".formatted(writtenDacId),
              "SELECT 1 FROM study WHERE study_id = %d FOR UPDATE".formatted(studyId),
              "SELECT 1 FROM dataset WHERE dataset_id = %d FOR NO KEY UPDATE"
                  .formatted(datasetId))) {
        other.begin();
        other.execute("SET LOCAL lock_timeout = '100ms'");
        assertThrows(UnableToExecuteStatementException.class, () -> other.execute(lock));
        other.rollback();
      }
      writer.rollback();
    }
  }

  @Test
  void lockForStudyWriteFailsWhenADatasetJoinsTheStudyBeforeTheStudyLock() {
    Integer joining =
        datasetDAO.insertDataset(
            "joining " + UUID.randomUUID(), user.getUserId(), null, null, null);
    CompletableFuture<List<Integer>> write;
    try (Handle mover = jdbi.open()) {
      mover.begin();
      mover.execute("SELECT 1 FROM study WHERE study_id = ? FOR UPDATE", studyId);
      mover.execute("UPDATE dataset SET study_id = ? WHERE dataset_id = ?", studyId, joining);
      write =
          CompletableFuture.supplyAsync(
              () ->
                  jdbi.inTransaction(
                      h -> DatasetPublication.lockForStudyWrite(h, studyId, List.of())));
      awaitABlockedSession(jdbi, mover);
      mover.commit();
    }

    ExecutionException e =
        assertThrows(ExecutionException.class, () -> write.get(10, TimeUnit.SECONDS));
    assertInstanceOf(ConsentConflictException.class, e.getCause());
  }

  @Test
  void lockForStudyWriteFailsWhenADatasetLeavesTheStudyBeforeItsLock() {
    Integer otherStudyId =
        studyDAO.insertStudy(
            "study " + UUID.randomUUID(),
            "description",
            "pi",
            null,
            List.of("Genomic"),
            true,
            user.getUserId(),
            UUID.randomUUID());
    CompletableFuture<List<Integer>> write;
    try (Handle mover = jdbi.open()) {
      mover.begin();
      mover.execute(
          "UPDATE dataset SET study_id = ? WHERE dataset_id = ?", otherStudyId, datasetId);
      write =
          CompletableFuture.supplyAsync(
              () ->
                  jdbi.inTransaction(
                      h -> DatasetPublication.lockForStudyWrite(h, studyId, List.of())));
      awaitABlockedSession(jdbi, mover);
      mover.commit();
    }

    ExecutionException e =
        assertThrows(ExecutionException.class, () -> write.get(10, TimeUnit.SECONDS));
    assertInstanceOf(ConsentConflictException.class, e.getCause());
  }

  @Test
  void lockForStudyWriteIsNotFoundWhenTheStudyIsDeletedBeforeItsLock() {
    CompletableFuture<List<Integer>> write;
    try (Handle deleter = jdbi.open()) {
      deleter.begin();
      deleter.execute("UPDATE dataset SET study_id = NULL WHERE study_id = ?", studyId);
      deleter.execute("DELETE FROM study WHERE study_id = ?", studyId);
      write =
          CompletableFuture.supplyAsync(
              () ->
                  jdbi.inTransaction(
                      h -> DatasetPublication.lockForStudyWrite(h, studyId, List.of())));
      awaitABlockedSession(jdbi, deleter);
      deleter.commit();
    }

    ExecutionException e =
        assertThrows(ExecutionException.class, () -> write.get(10, TimeUnit.SECONDS));
    assertInstanceOf(NotFoundException.class, e.getCause());
  }

  @Test
  void lockForStudyWriteIsNotFoundForAJoiningDatasetThatIsGone() {
    Handle handle = jdbi.open();
    try (handle) {
      handle.begin();
      List<Integer> gone = List.of(-1);
      List<Integer> noDacs = List.of();
      assertThrows(
          NotFoundException.class,
          () -> DatasetPublication.lockForStudyWrite(handle, null, gone, noDacs));
      handle.rollback();
    }
  }

  @Test
  void lockForStudyWriteFailsWhenADacChangesBeforeTheDatasetLock() {
    Integer newDacId =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    CompletableFuture<List<Integer>> write;
    try (Handle mover = jdbi.open()) {
      mover.begin();
      mover.execute("UPDATE dataset SET dac_id = ? WHERE dataset_id = ?", newDacId, datasetId);
      write =
          CompletableFuture.supplyAsync(
              () ->
                  jdbi.inTransaction(
                      h -> DatasetPublication.lockForStudyWrite(h, studyId, List.of())));
      awaitABlockedSession(jdbi, mover);
      mover.commit();
    }

    ExecutionException e =
        assertThrows(ExecutionException.class, () -> write.get(10, TimeUnit.SECONDS));
    assertInstanceOf(ConsentConflictException.class, e.getCause());
  }

  static void awaitABlockedSession(Jdbi jdbi, Handle blocker) {
    int blockerPid = blocker.createQuery("SELECT pg_backend_pid()").mapTo(Integer.class).one();
    Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
    while (Instant.now().isBefore(deadline)) {
      boolean waiting =
          jdbi.withHandle(
              h ->
                  h.createQuery(
                          """
                          SELECT EXISTS (
                              SELECT 1 FROM pg_stat_activity
                              WHERE :pid = ANY(pg_blocking_pids(pid)))
                          FROM pg_sleep(0.02)
                          """)
                      .bind("pid", blockerPid)
                      .mapTo(Boolean.class)
                      .one());
      if (waiting) {
        return;
      }
    }
    throw new AssertionError("The write never waited for the dataset lock");
  }
}
