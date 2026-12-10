package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.User;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SearchRowServiceDAOTest extends DAOTestHelper {

  private SearchRowServiceDAO serviceDAO;
  private User admin;
  private Integer dacId;
  private Integer datasetId;

  @BeforeEach
  void setUp() {
    serviceDAO = new SearchRowServiceDAO(jdbi);
    admin = createUser();
    dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", admin.getUserId());
    datasetId =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(),
            admin.getUserId(),
            null,
            "{\"generalUse\": true}",
            dacId);
    jdbi.useTransaction(h -> DatasetPublication.publish(h, admin.getUserId(), List.of(datasetId)));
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

  @Test
  void aRebuildWritesThePublishedRow() {
    executeSql("UPDATE dataset SET name = 'renamed' WHERE dataset_id = " + datasetId);

    assertTrue(serviceDAO.rebuild(datasetId));
    assertTrue(document().contains("renamed"));
  }

  @Test
  void aRebuildOfAMissingDatasetWritesNothing() {
    assertFalse(serviceDAO.rebuild(-1));
  }

  /** The rebuild waits for the removal's lock, then sees it, so it cannot publish again. */
  @Test
  void aRemovalDuringTheRebuildIsKept() throws Exception {
    CompletableFuture<Boolean> rebuild;
    try (Handle remover = jdbi.open()) {
      remover.begin();
      DatasetPublication.remove(remover, admin.getUserId(), List.of(datasetId));
      rebuild = CompletableFuture.supplyAsync(() -> serviceDAO.rebuild(datasetId));
      awaitABlockedSession(remover);
      remover.commit();
    }

    assertFalse(rebuild.get(10, TimeUnit.SECONDS));
    assertNull(document());
    assertNull(datasetDAO.findDatasetById(datasetId).getIndexedDate());
  }

  /** A delete that commits while the rebuild waits for the dataset lock leaves nothing to build. */
  @Test
  void aDatasetDeletedDuringTheRebuildIsSkipped() throws Exception {
    CompletableFuture<Boolean> rebuild;
    try (Handle deleter = jdbi.open()) {
      deleter.begin();
      deleter.execute("SELECT 1 FROM dataset WHERE dataset_id = ? FOR UPDATE", datasetId);
      rebuild = CompletableFuture.supplyAsync(() -> serviceDAO.rebuild(datasetId));
      awaitABlockedSession(deleter);
      deleter.execute("DELETE FROM dataset_audit WHERE dataset_id = ?", datasetId);
      deleter.execute("DELETE FROM dataset WHERE dataset_id = ?", datasetId);
      deleter.commit();
    }

    assertFalse(rebuild.get(10, TimeUnit.SECONDS));
    assertNull(document());
  }

  @Test
  void aDacChangeDuringTheRebuildIsAConflict() throws Exception {
    Integer otherDacId =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", admin.getUserId());
    CompletableFuture<Boolean> rebuild;
    try (Handle mover = jdbi.open()) {
      mover.begin();
      mover.execute("SELECT 1 FROM dataset WHERE dataset_id = ? FOR UPDATE", datasetId);
      rebuild = CompletableFuture.supplyAsync(() -> serviceDAO.rebuild(datasetId));
      awaitABlockedSession(mover);
      mover.execute("UPDATE dataset SET dac_id = ? WHERE dataset_id = ?", otherDacId, datasetId);
      mover.commit();
    }

    ExecutionException e =
        assertThrows(ExecutionException.class, () -> rebuild.get(10, TimeUnit.SECONDS));
    assertInstanceOf(ConsentConflictException.class, e.getCause());
  }

  /** The rebuild takes the DAC lock before the dataset lock, as a live write does. */
  @Test
  void aRebuildWaitsForItsDac() throws Exception {
    CompletableFuture<Boolean> rebuild;
    try (Handle dacWriter = jdbi.open()) {
      dacWriter.begin();
      dacWriter.execute("SELECT 1 FROM dac WHERE dac_id = ? FOR UPDATE", dacId);
      rebuild = CompletableFuture.supplyAsync(() -> serviceDAO.rebuild(datasetId));
      awaitABlockedSession(dacWriter);
      dacWriter.commit();
    }

    assertTrue(rebuild.get(10, TimeUnit.SECONDS));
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
    throw new AssertionError("The rebuild never waited for the lock");
  }
}
