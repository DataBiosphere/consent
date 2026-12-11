package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.NotFoundException;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.StudyAssetRecordDAO;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyPatch;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.DatasetInsert;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.DatasetUpdate;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.StudyInsert;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.StudyUpdate;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

class StudySearchRowWritesTest extends DAOTestHelper {

  private DatasetServiceDAO serviceDAO;
  private User user;
  private Integer dacId;
  private Integer studyId;
  private Integer datasetId;

  /** A study with one open dataset in a DAC, which is not published. */
  @BeforeEach
  void setUp() {
    serviceDAO = new DatasetServiceDAO(jdbi, true);
    user = createUser();
    dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    studyId =
        studyDAO.insertStudy(
            "study " + UUID.randomUUID(),
            "description",
            "pi",
            null,
            List.of("Genomic"),
            true,
            user.getUserId(),
            UUID.randomUUID());
    datasetId = insertDataset();
  }

  private Integer insertDataset() {
    Integer id =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(),
            user.getUserId(),
            null,
            "{\"generalUse\": true}",
            dacId);
    datasetDAO.updateStudyId(id, studyId);
    return id;
  }

  private void publish(Integer id) {
    jdbi.useTransaction(h -> DatasetPublication.publish(h, user.getUserId(), List.of(id)));
  }

  private void remove(Integer id) {
    jdbi.useTransaction(h -> DatasetPublication.remove(h, user.getUserId(), List.of(id)));
  }

  private String document(Integer id) {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    "SELECT document::text FROM dataset_search_document WHERE dataset_id = :id")
                .bind("id", id)
                .mapTo(String.class)
                .findOne()
                .orElse(null));
  }

  private boolean published(Integer id) {
    return datasetDAO.findDatasetById(id).getIndexedDate() != null;
  }

  private List<String> indexAudits(Integer id) {
    return datasetDAO.findAuditsByDatasetId(id).stream()
        .map(a -> a.getAction())
        .filter(a -> a.equals("INDEXED") || a.equals("DEINDEXED"))
        .toList();
  }

  /** Runs the change while each search row write fails, and checks that the change failed. */
  private void failingRowWrites(Executable change) {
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
  }

  private StudyInsert studyInsert(String name) {
    return new StudyInsert(
        name,
        "description",
        List.of("Genomic"),
        "pi",
        null,
        null,
        true,
        user.getUserId(),
        List.of(),
        List.of(),
        UUID.randomUUID());
  }

  private DatasetInsert datasetInsert(String name) {
    return new DatasetInsert(
        name,
        dacId,
        new DataUseBuilder().setGeneralUse(true).build(),
        user.getUserId(),
        List.of(),
        List.of());
  }

  private List<Integer> register(DatasetServiceDAO dao, String datasetName) throws Exception {
    return dao.insertDatasetRegistration(
        studyInsert("registered " + UUID.randomUUID()), List.of(datasetInsert(datasetName)));
  }

  private DatasetServiceDAO.StudyUpdateResult updateStudy(
      DatasetServiceDAO dao, String name, List<DatasetInsert> inserts) {
    return updateStudy(dao, name, List.of(), inserts);
  }

  private DatasetServiceDAO.StudyUpdateResult updateStudy(
      DatasetServiceDAO dao,
      String name,
      List<DatasetUpdate> updates,
      List<DatasetInsert> inserts) {
    Study study = studyDAO.findStudyById(studyId);
    return dao.updateStudy(
        new StudyUpdate(
            name,
            studyId,
            study.getDescription(),
            study.getDataTypes(),
            study.getPiName(),
            null,
            null,
            study.getPublicVisibility(),
            user.getUserId(),
            List.of(),
            List.of()),
        updates,
        inserts);
  }

  @Test
  void aRegistrationPublishesItsDatasets() throws Exception {
    Integer registered = register(serviceDAO, "registered dataset").getFirst();

    assertTrue(published(registered));
    assertTrue(document(registered).contains("registered dataset"));
    assertEquals(List.of("INDEXED"), indexAudits(registered));
  }

  @Test
  void aRegistrationWritesNoRowWhileTheWritesAreOff() throws Exception {
    Integer registered = register(new DatasetServiceDAO(jdbi), "registered dataset").getFirst();

    assertNull(document(registered));
    assertFalse(published(registered));
  }

  @Test
  void aRegistrationWithoutDatasetsPublishesNothing() throws Exception {
    assertEquals(
        List.of(),
        serviceDAO.insertDatasetRegistration(
            studyInsert("registered " + UUID.randomUUID()), List.of()));
  }

  @Test
  void aFailedRowWriteRollsBackARegistration() {
    String name = "registered " + UUID.randomUUID();

    failingRowWrites(() -> register(serviceDAO, name));

    assertNull(datasetDAO.getDatasetByName(name));
  }

  @Test
  void aStudyUpdateRefreshesThePublishedRowsAndPublishesTheAddedDataset() {
    publish(datasetId);
    Integer unpublished = insertDataset();

    List<Integer> added =
        updateStudy(serviceDAO, "updated study", List.of(datasetInsert("added dataset")))
            .insertedDatasetIds();

    assertTrue(document(datasetId).contains("updated study"));
    assertNull(document(unpublished));
    assertFalse(published(unpublished));
    assertTrue(document(added.getFirst()).contains("updated study"));
    assertEquals(List.of("INDEXED"), indexAudits(added.getFirst()));
  }

  @Test
  void aStudyUpdateDoesNotPublishARemovedDatasetAgain() {
    publish(datasetId);
    remove(datasetId);

    updateStudy(serviceDAO, "updated study", List.of());

    assertNull(document(datasetId));
    assertFalse(published(datasetId));
  }

  @Test
  void aStudyUpdateWritesNoRowWhileTheWritesAreOff() {
    publish(datasetId);

    updateStudy(new DatasetServiceDAO(jdbi), "updated study", List.of());

    assertFalse(document(datasetId).contains("updated study"));
  }

  @Test
  void aFailedRowWriteRollsBackAStudyUpdate() {
    publish(datasetId);
    String document = document(datasetId);
    String name = studyDAO.findStudyById(studyId).getName();

    String datasetName = datasetDAO.findDatasetById(datasetId).getName();
    List<DatasetUpdate> updates = List.of(datasetUpdate("updated dataset"));

    failingRowWrites(() -> updateStudy(serviceDAO, "updated study", updates, List.of()));

    assertEquals(name, studyDAO.findStudyById(studyId).getName());
    assertEquals(datasetName, datasetDAO.findDatasetById(datasetId).getName());
    assertEquals(document, document(datasetId));
  }

  @Test
  void aStudyUpdateRefreshesTheRowOfADatasetItUpdates() {
    publish(datasetId);

    updateStudy(serviceDAO, "updated study", List.of(datasetUpdate("updated dataset")), List.of());

    assertTrue(document(datasetId).contains("updated dataset"));
  }

  @Test
  void aStudyUpdateFailsWhenTheDacOfADatasetItUpdatesChanged() {
    Integer newDacId =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    datasetDAO.updateDatasetDacId(datasetId, newDacId);
    List<DatasetUpdate> updates = List.of(datasetUpdate("updated dataset"));

    assertThrows(
        ConsentConflictException.class,
        () -> updateStudy(serviceDAO, "updated study", updates, List.of()));
    assertEquals(newDacId, datasetDAO.findDatasetById(datasetId).getDacId());
  }

  @Test
  void aStudyUpdateChecksTheDacWhileTheWritesAreOff() {
    Integer newDacId =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    datasetDAO.updateDatasetDacId(datasetId, newDacId);
    DatasetServiceDAO writesOff = new DatasetServiceDAO(jdbi);
    List<DatasetUpdate> updates = List.of(datasetUpdate("updated dataset"));

    assertThrows(
        ConsentConflictException.class,
        () -> updateStudy(writesOff, "updated study", updates, List.of()));
  }

  @Test
  void aStudyUpdateFailsWhenADatasetItUpdatesLeftTheStudy() {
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
    datasetDAO.updateStudyId(datasetId, otherStudyId);
    List<DatasetUpdate> updates = List.of(datasetUpdate("updated dataset"));

    assertThrows(
        ConsentConflictException.class,
        () -> updateStudy(serviceDAO, "updated study", updates, List.of()));
  }

  private DatasetUpdate datasetUpdate(String name) {
    return new DatasetUpdate(datasetId, name, user.getUserId(), dacId, List.of(), List.of());
  }

  private void patchStudy(DatasetServiceDAO dao, String name) {
    StudyPatch patch =
        new StudyPatch(
            name, null, null, null, null, null, null, null, null, null, null, null, null, null,
            null, null, null, null);
    dao.patchStudy(studyDAO.findStudyById(studyId), user, patch);
  }

  @Test
  void aStudyPatchRefreshesThePublishedRows() {
    publish(datasetId);

    patchStudy(serviceDAO, "patched study");

    assertTrue(document(datasetId).contains("patched study"));
  }

  @Test
  void aStudyPatchWritesNoRowWhileTheWritesAreOff() {
    publish(datasetId);

    patchStudy(new DatasetServiceDAO(jdbi), "patched study");

    assertFalse(document(datasetId).contains("patched study"));
  }

  @Test
  void aFailedRowWriteRollsBackAStudyPatch() {
    publish(datasetId);
    String name = studyDAO.findStudyById(studyId).getName();

    failingRowWrites(() -> patchStudy(serviceDAO, "patched study"));

    assertEquals(name, studyDAO.findStudyById(studyId).getName());
  }

  @Test
  void aStudyPatchKeepsTheStoredValuesOfTheFieldsItLeavesOut() {
    Study readBeforeARename = studyDAO.findStudyById(studyId);
    executeSql("UPDATE study SET name = 'renamed study' WHERE study_id = %d".formatted(studyId));
    StudyPatch descriptionOnly =
        new StudyPatch(
            null,
            null,
            "new description",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);

    serviceDAO.patchStudy(readBeforeARename, user, descriptionOnly);

    assertEquals("renamed study", studyDAO.findStudyById(studyId).getName());
  }

  @Test
  void aPatchOfAStudyThatIsGoneIsNotFound() {
    Study gone = studyDAO.findStudyById(studyId);
    gone.setStudyId(-1);
    StudyPatch patch =
        new StudyPatch(
            "patched study",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null);

    assertThrows(NotFoundException.class, () -> serviceDAO.patchStudy(gone, user, patch));
  }

  @Test
  void aCustodianChangeRefreshesThePublishedRows() {
    publish(datasetId);

    serviceDAO.updateStudyCustodians(studyId, "[\"first@example.com\"]");
    serviceDAO.updateStudyCustodians(studyId, "[\"second@example.com\"]");

    assertTrue(document(datasetId).contains("second@example.com"));
    assertEquals(
        1,
        studyDAO.findStudyById(studyId).getProperties().stream()
            .filter(p -> p.getKey().equals("dataCustodianEmail"))
            .count());
  }

  @Test
  void aCustodianChangeReturnsTheDatasetsOfTheStudy() {
    assertEquals(
        Set.of(datasetId), serviceDAO.updateStudyCustodians(studyId, "[\"a@example.com\"]"));
  }

  @Test
  void aCustodianChangeWaitsForTheStudyLockWhileTheWritesAreOff() throws Exception {
    DatasetServiceDAO writesOff = new DatasetServiceDAO(jdbi);
    CompletableFuture<Set<Integer>> write;
    try (Handle blocker = jdbi.open()) {
      blocker.begin();
      blocker.execute("SELECT 1 FROM study WHERE study_id = ? FOR NO KEY UPDATE", studyId);
      write =
          CompletableFuture.supplyAsync(
              () -> writesOff.updateStudyCustodians(studyId, "[\"a@example.com\"]"));
      assertThrows(TimeoutException.class, () -> write.get(500, TimeUnit.MILLISECONDS));
      blocker.rollback();
    }

    assertEquals(Set.of(datasetId), write.get(10, TimeUnit.SECONDS));
  }

  @Test
  void aCustodianChangeReplacesAPropertyThatIsNotJsonTyped() {
    publish(datasetId);
    studyDAO.insertStudyProperty(studyId, "dataCustodianEmail", "string", "old@example.com");

    serviceDAO.updateStudyCustodians(studyId, "[\"new@example.com\"]");

    assertSingleJsonCustodians("[\"new@example.com\"]");
    assertTrue(document(datasetId).contains("new@example.com"));
  }

  @Test
  void aStudyPatchReplacesACustodianPropertyThatIsNotJsonTyped() {
    studyDAO.insertStudyProperty(studyId, "dataCustodianEmail", "string", "old@example.com");
    StudyPatch patch =
        new StudyPatch(
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            List.of("new@example.com"),
            null,
            null,
            null,
            null,
            null);

    serviceDAO.patchStudy(studyDAO.findStudyById(studyId), user, patch);

    assertSingleJsonCustodians("[\"new@example.com\"]");
  }

  @Test
  void aCustodianChangeCollapsesDuplicateCustodianProperties() {
    studyDAO.insertStudyProperty(studyId, "dataCustodianEmail", "string", "old@example.com");
    studyDAO.insertStudyProperty(studyId, "dataCustodianEmail", "json", "[\"older@example.com\"]");

    serviceDAO.updateStudyCustodians(studyId, "[\"new@example.com\"]");

    assertSingleJsonCustodians("[\"new@example.com\"]");
  }

  private void assertSingleJsonCustodians(String expected) {
    List<StudyProperty> custodians =
        studyDAO.findStudyById(studyId).getProperties().stream()
            .filter(p -> p.getKey().equals("dataCustodianEmail"))
            .toList();
    assertEquals(1, custodians.size());
    assertEquals(PropertyType.Json, custodians.getFirst().getType());
    assertEquals(expected, custodians.getFirst().getValue().toString());
  }

  @Test
  void aCustodianChangeToAMissingStudyIsNotFound() {
    assertThrows(
        NotFoundException.class, () -> serviceDAO.updateStudyCustodians(-1, "[\"a@example.com\"]"));
  }

  @Test
  void aFailedRowWriteRollsBackACustodianChange() {
    publish(datasetId);

    failingRowWrites(
        () -> serviceDAO.updateStudyCustodians(studyId, "[\"custodian@example.com\"]"));

    assertTrue(
        studyDAO.findStudyById(studyId).getProperties().stream()
            .noneMatch(p -> p.getKey().equals("dataCustodianEmail")));
  }

  @Test
  void anAssetResyncRefreshesThePublishedRows() {
    publish(datasetId);
    executeSql("UPDATE study SET name = 'renamed study' WHERE study_id = %d".formatted(studyId));

    serviceDAO.syncStudyAssets(studyId);

    assertTrue(document(datasetId).contains("renamed study"));
  }

  @Test
  void anAssetResyncRefreshesTheRowsAfterTheSync() {
    publish(datasetId);
    // Stored directly, so only the sync gives the model the id its identifier comes from
    studyDAO.insertStudyProperty(
        studyId, "models", PropertyType.Json.toString(), "[{\"name\": \"A\"}]");

    serviceDAO.syncStudyAssets(studyId);

    assertTrue(document(datasetId).contains("DUOS-M-"));
  }

  @Test
  void anAssetResyncWritesNoRowWhileTheWritesAreOff() {
    publish(datasetId);
    executeSql("UPDATE study SET name = 'renamed study' WHERE study_id = %d".formatted(studyId));

    new DatasetServiceDAO(jdbi).syncStudyAssets(studyId);

    assertFalse(document(datasetId).contains("renamed study"));
  }

  @Test
  void aFailedRowWriteRollsBackTheAssetResync() {
    publish(datasetId);
    studyDAO.insertStudyProperty(
        studyId, "workspaces", PropertyType.Json.toString(), "[{\"workspaceId\": \"w-1\"}]");

    failingRowWrites(() -> serviceDAO.syncStudyAssets(studyId));

    assertTrue(jdbi.onDemand(StudyAssetRecordDAO.class).findWorkspacesByStudyId(studyId).isEmpty());
  }

  @Test
  void onlyALockTimeoutOrADeadlockIsALockFailure() {
    assertTrue(
        DatasetServiceDAO.isLockFailure(new RuntimeException(new SQLException("x", "55P03"))));
    assertTrue(
        DatasetServiceDAO.isLockFailure(new RuntimeException(new SQLException("x", "40P01"))));
    assertFalse(
        DatasetServiceDAO.isLockFailure(new RuntimeException(new SQLException("x", "23505"))));
    assertFalse(DatasetServiceDAO.isLockFailure(new RuntimeException(new SQLException("x"))));
  }

  @Test
  void anAssetResyncOfAStudyThatIsGoneIsNotFound() {
    assertThrows(NotFoundException.class, () -> serviceDAO.syncStudyAssets(-1));
  }

  @Test
  void aStudyDeleteDeletesTheRowsOfItsDatasets() {
    publish(datasetId);
    Study study = studyDAO.findStudyById(studyId);

    serviceDAO.deleteStudy(study, datasetDAO.findDatasetsByIdList(List.of(datasetId)), user);

    assertNull(document(datasetId));
  }
}
