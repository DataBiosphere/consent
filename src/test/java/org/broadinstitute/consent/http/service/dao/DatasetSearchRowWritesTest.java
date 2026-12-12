package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.NotFoundException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.models.DataUse;
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.DatasetPatch;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.ApprovalUpdate;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.DatasetUpdate;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

class DatasetSearchRowWritesTest extends DAOTestHelper {

  private DatasetServiceDAO serviceDAO;
  private User user;
  private Integer dacId;
  private Integer datasetId;

  /** An open dataset in a DAC, in a study, that is not published. */
  @BeforeEach
  void setUp() {
    serviceDAO = new DatasetServiceDAO(jdbi, true);
    user = createUser();
    dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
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

  private void publish() {
    jdbi.useTransaction(h -> DatasetPublication.publish(h, user.getUserId(), List.of(datasetId)));
  }

  private void remove() {
    jdbi.useTransaction(h -> DatasetPublication.remove(h, user.getUserId(), List.of(datasetId)));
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

  private boolean published() {
    return datasetDAO.findDatasetById(datasetId).getIndexedDate() != null;
  }

  private String dataUseCodes() {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    """
                    SELECT array_to_string(data_use_codes, ',')
                    FROM dataset_search_document WHERE dataset_id = :id
                    """)
                .bind("id", datasetId)
                .mapTo(String.class)
                .one());
  }

  /** Asserts that a failed search row write rolls back the whole change. */
  private void assertRollsBack(Executable change) {
    publish();
    Dataset before = datasetDAO.findDatasetById(datasetId);
    String document = document();
    executeSql(
        """
        CREATE OR REPLACE FUNCTION fail_search_row_write() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN RAISE EXCEPTION 'search row write failed'; END $$;
        DROP TRIGGER IF EXISTS fail_search_row_write ON dataset_search_document;
        CREATE TRIGGER fail_search_row_write BEFORE INSERT OR UPDATE ON dataset_search_document
            FOR EACH ROW EXECUTE FUNCTION fail_search_row_write();
        """);
    try {
      RuntimeException e = assertThrows(RuntimeException.class, change);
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

    Dataset after = datasetDAO.findDatasetById(datasetId);
    assertEquals(before.getName(), after.getName());
    assertEquals(before.getDataUse().toString(), after.getDataUse().toString());
    assertEquals(before.getDacApproval(), after.getDacApproval());
    assertEquals(document, document());
  }

  private void patch(DatasetServiceDAO dao, String name) {
    dao.patchDataset(datasetId, user, new DatasetPatch(name, List.of()));
  }

  @Test
  void aPatchRefreshesThePublishedRow() {
    publish();

    patch(serviceDAO, "patched");

    assertTrue(document().contains("patched"));
  }

  @Test
  void anUpdateRefreshesThePublishedRow() {
    publish();

    serviceDAO.updateDataset(
        new DatasetUpdate(datasetId, "updated", user.getUserId(), dacId, List.of(), List.of()));

    assertTrue(document().contains("updated"));
  }

  @Test
  void aDataUseChangeRefreshesThePublishedRow() {
    publish();
    Dataset dataset = datasetDAO.findDatasetById(datasetId);
    DataUse dataUse = new DataUseBuilder().setHmbResearch(true).build();

    serviceDAO.updateDatasetDataUse(user, dataset, dataUse, "Health and medical use");

    assertEquals("hmb", dataUseCodes());
  }

  @Test
  void anApprovalRefreshesThePublishedRow() {
    publish();

    serviceDAO.updateDatasetApproval(datasetId, dacId, true, user.getUserId());

    assertTrue(datasetDAO.findDatasetById(datasetId).getDacApproval());
    assertTrue(document().contains("\"dacApproval\": true"));
  }

  @Test
  void anApprovalOfAnUnpublishedDatasetDoesNotPublishIt() {
    assertEquals(
        List.of(),
        serviceDAO.updateDatasetApproval(datasetId, dacId, true, user.getUserId()).indexIds());

    assertTrue(datasetDAO.findDatasetById(datasetId).getDacApproval());
    assertNull(document());
    assertFalse(published());
  }

  @Test
  void aChangeToAnUnpublishedDatasetWritesNoRow() {
    patch(serviceDAO, "patched");

    assertNull(document());
    assertFalse(published());
  }

  @Test
  void aChangeToARemovedDatasetDoesNotPublishItAgain() {
    publish();
    remove();

    patch(serviceDAO, "patched");

    assertNull(document());
    assertFalse(published());
  }

  @Test
  void aChangeWritesNoRowWhileTheWritesAreOff() {
    publish();

    patch(new DatasetServiceDAO(jdbi), "patched");

    assertTrue(document().contains("dataset "));
    assertFalse(document().contains("patched"));
  }

  @Test
  void aFailedRowWriteRollsBackAPatch() {
    assertRollsBack(() -> patch(serviceDAO, "patched"));
  }

  @Test
  void aFailedRowWriteRollsBackAnUpdate() {
    assertRollsBack(
        () ->
            serviceDAO.updateDataset(
                new DatasetUpdate(
                    datasetId, "updated", user.getUserId(), dacId, List.of(), List.of())));
  }

  @Test
  void aFailedRowWriteRollsBackADataUseChange() {
    DataUse dataUse = new DataUseBuilder().setHmbResearch(true).build();
    assertRollsBack(
        () ->
            serviceDAO.updateDatasetDataUse(
                user, datasetDAO.findDatasetById(datasetId), dataUse, "Health and medical use"));
  }

  @Test
  void anApprovalWhileTheWritesAreOffStillGoesToElasticsearch() {
    assertEquals(
        List.of(datasetId),
        new DatasetServiceDAO(jdbi)
            .updateDatasetApproval(datasetId, dacId, true, user.getUserId())
            .indexIds());
  }

  @Test
  void aSecondApprovalWritesNothing() {
    publish();
    serviceDAO.updateDatasetApproval(datasetId, dacId, true, user.getUserId());

    assertEquals(
        new ApprovalUpdate(true, List.of()),
        serviceDAO.updateDatasetApproval(datasetId, dacId, true, user.getUserId()));
  }

  @Test
  void aDenialWaitingOnAnApprovalFailsAndKeepsTheApproval() {
    DatasetServiceDAO writesOff = new DatasetServiceDAO(jdbi);
    Integer userId = user.getUserId();
    CompletableFuture<ApprovalUpdate> denial;
    try (Handle approver = jdbi.open()) {
      approver.begin();
      approver.execute("UPDATE dataset SET dac_approval = true WHERE dataset_id = ?", datasetId);
      denial =
          CompletableFuture.supplyAsync(
              () -> writesOff.updateDatasetApproval(datasetId, dacId, false, userId));
      DatasetPublicationTest.awaitABlockedSession(jdbi, approver);
      approver.commit();
    }

    ExecutionException e =
        assertThrows(ExecutionException.class, () -> denial.get(10, TimeUnit.SECONDS));
    assertInstanceOf(IllegalArgumentException.class, e.getCause());
    assertTrue(datasetDAO.findDatasetById(datasetId).getDacApproval());
  }

  @Test
  void anApprovalOfADeletedDatasetIsNotFound() {
    Integer userId = user.getUserId();
    serviceDAO.deleteDataset(datasetDAO.findDatasetById(datasetId), userId);

    assertThrows(
        NotFoundException.class,
        () -> serviceDAO.updateDatasetApproval(datasetId, dacId, true, userId));
  }

  @Test
  void anApprovalAfterADacMoveIsNotFoundAndChangesNothing() {
    Integer userId = user.getUserId();
    Integer otherDacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", userId);
    datasetDAO.updateDatasetDacId(datasetId, otherDacId);

    assertThrows(
        NotFoundException.class,
        () -> serviceDAO.updateDatasetApproval(datasetId, dacId, true, userId));
    assertNull(datasetDAO.findDatasetById(datasetId).getDacApproval());
  }

  @Test
  void aFailedRowWriteRollsBackAnApproval() {
    assertRollsBack(
        () -> serviceDAO.updateDatasetApproval(datasetId, dacId, true, user.getUserId()));
  }

  @Test
  void aDatasetDeleteDeletesItsRow() {
    publish();

    serviceDAO.deleteDataset(datasetDAO.findDatasetById(datasetId), user.getUserId());

    assertNull(document());
  }
}
