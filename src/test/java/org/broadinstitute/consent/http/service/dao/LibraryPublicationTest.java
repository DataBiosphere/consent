package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.NotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.DatasetAudit;
import org.broadinstitute.consent.http.models.User;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class LibraryPublicationTest extends DAOTestHelper {

  private DatasetServiceDAO serviceDAO;
  private User user;
  private Integer datasetId;

  /** An open dataset in a DAC, in a study, that is not published. */
  @BeforeEach
  void setUp() {
    serviceDAO = new DatasetServiceDAO(jdbi, true);
    user = createUser();
    Integer dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    Integer studyId =
        studyDAO.insertStudy(
            "study " + UUID.randomUUID(),
            "description",
            "pi",
            null,
            List.of("Genomic"),
            true,
            user.getUserId(),
            UUID.randomUUID());
    datasetId =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(),
            user.getUserId(),
            null,
            "{\"generalUse\": true}",
            dacId);
    datasetDAO.updateStudyId(datasetId, studyId);
  }

  private String document() {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    "SELECT document::text FROM dataset_search_document WHERE dataset_id = :id")
                .bind("id", datasetId)
                .mapTo(String.class)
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
        .sorted(Comparator.comparing(DatasetAudit::getDataSetAuditId))
        .map(DatasetAudit::getAction)
        .filter(a -> a.equals("INDEXED") || a.equals("DEINDEXED"))
        .toList();
  }

  @Test
  void aPublishSetsTheDateWritesTheRowAndAudits() {
    serviceDAO.publishInLibrary(datasetId, user.getUserId());

    assertNotNull(indexedDate());
    assertNotNull(document());
    assertEquals(List.of("INDEXED"), audits());
  }

  @Test
  void aPublishOfAnUnknownDatasetIsNotFound() {
    assertThrows(NotFoundException.class, () -> serviceDAO.publishInLibrary(-1, user.getUserId()));
  }

  @Test
  void aSecondPublishBuildsTheRowAgainWithNoAudit() {
    serviceDAO.publishInLibrary(datasetId, user.getUserId());
    datasetDAO.updateDatasetName(datasetId, "renamed");

    serviceDAO.publishInLibrary(datasetId, user.getUserId());

    assertTrue(document().contains("renamed"));
    assertEquals(List.of("INDEXED"), audits());
  }

  @Test
  void aRemovalClearsTheDateDeletesTheRowAndAudits() {
    serviceDAO.publishInLibrary(datasetId, user.getUserId());

    serviceDAO.removeFromLibrary(datasetId, user.getUserId());

    assertNull(indexedDate());
    assertNull(document());
    assertEquals(List.of("INDEXED", "DEINDEXED"), audits());
  }

  @Test
  void updateDatasetIndexWritesNothingWhileTheWritesAreOn() {
    serviceDAO.publishInLibrary(datasetId, user.getUserId());
    serviceDAO.removeFromLibrary(datasetId, user.getUserId());

    serviceDAO.updateDatasetIndex(datasetId, user.getUserId(), true);
    assertNull(indexedDate());
    serviceDAO.publishInLibrary(datasetId, user.getUserId());
    serviceDAO.updateDatasetIndex(datasetId, user.getUserId(), false);

    assertNotNull(indexedDate());
    assertNotNull(document());
    assertEquals(List.of("INDEXED", "DEINDEXED", "INDEXED"), audits());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void aDacMoveDuringTheChangeFailsIt(boolean publishing) {
    if (!publishing) {
      serviceDAO.publishInLibrary(datasetId, user.getUserId());
    }
    Integer newDacId =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    CompletableFuture<Void> change;
    try (Handle mover = jdbi.open()) {
      mover.begin();
      mover.execute("UPDATE dataset SET dac_id = ? WHERE dataset_id = ?", newDacId, datasetId);
      change =
          CompletableFuture.runAsync(
              () -> {
                if (publishing) {
                  serviceDAO.publishInLibrary(datasetId, user.getUserId());
                } else {
                  serviceDAO.removeFromLibrary(datasetId, user.getUserId());
                }
              });
      awaitABlockedSession(mover);
      mover.commit();
    }

    ExecutionException e =
        assertThrows(ExecutionException.class, () -> change.get(10, TimeUnit.SECONDS));
    assertInstanceOf(ConsentConflictException.class, e.getCause());
    assertEquals(!publishing, indexedDate() != null);
  }

  @Test
  void aMissingDatasetIsNotFoundForAPublishAndChangesNothingForARemoval() {
    Integer missingId = datasetId + 1000;
    Integer userId = user.getUserId();
    assertThrows(NotFoundException.class, () -> serviceDAO.publishInLibrary(missingId, userId));
    assertDoesNotThrow(() -> serviceDAO.removeFromLibrary(missingId, userId));
  }

  @Test
  void nothingChangesWhileTheWritesAreOff() {
    DatasetServiceDAO writesOff = new DatasetServiceDAO(jdbi);

    writesOff.publishInLibrary(datasetId, user.getUserId());
    assertNull(indexedDate());
    serviceDAO.publishInLibrary(datasetId, user.getUserId());
    writesOff.removeFromLibrary(datasetId, user.getUserId());

    assertNotNull(indexedDate());
    assertNotNull(document());
    assertEquals(List.of("INDEXED"), audits());
  }

  @Test
  void aFailedRowWriteRollsBackThePublish() {
    executeSql(
        """
        CREATE OR REPLACE FUNCTION fail_search_row_write() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN RAISE EXCEPTION 'search row write failed'; END $$;
        DROP TRIGGER IF EXISTS fail_search_row_write ON dataset_search_document;
        CREATE TRIGGER fail_search_row_write BEFORE INSERT OR UPDATE ON dataset_search_document
            FOR EACH ROW EXECUTE FUNCTION fail_search_row_write();
        """);
    Integer userId = user.getUserId();
    try {
      RuntimeException e =
          assertThrows(
              RuntimeException.class, () -> serviceDAO.publishInLibrary(datasetId, userId));
      assertTrue(
          ExceptionUtils.getThrowableList(e).stream()
              .anyMatch(t -> String.valueOf(t.getMessage()).contains("search row write failed")));
    } finally {
      executeSql(
          """
          DROP TRIGGER IF EXISTS fail_search_row_write ON dataset_search_document;
          DROP FUNCTION IF EXISTS fail_search_row_write();
          """);
    }

    assertNull(indexedDate());
    assertEquals(List.of(), audits());
  }

  private void awaitABlockedSession(Handle blocker) {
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
    throw new AssertionError("No session waited on the blocker");
  }
}
