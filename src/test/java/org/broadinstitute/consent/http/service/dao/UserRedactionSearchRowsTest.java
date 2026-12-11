package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.models.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class UserRedactionSearchRowsTest extends DAOTestHelper {

  private User target;
  private User other;
  private User admin;
  private Integer dacId;
  private Integer createdByTarget;
  private Integer updatedByTarget;
  private Integer inTargetsStudy;
  private Integer unrelated;

  /**
   * Four published datasets: one the target created, one the target last updated, one in a study
   * the target created, and one that does not hold the target.
   */
  @BeforeEach
  void setUp() {
    target = createUserWithInstitution();
    // Each test user has the same display name, so the target gets its own.
    executeSql(
        "UPDATE users SET display_name = 'target %s' WHERE user_id = %d"
            .formatted(UUID.randomUUID(), target.getUserId()));
    target = userDAO.findUserById(target.getUserId());
    other = createUser();
    admin = createUser();
    dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", other.getUserId());
    createdByTarget = dataset(target, study(other));
    updatedByTarget = dataset(other, study(other));
    executeSql(
        "UPDATE dataset SET update_user_id = %d WHERE dataset_id = %d"
            .formatted(target.getUserId(), updatedByTarget));
    inTargetsStudy = dataset(other, study(target));
    unrelated = dataset(other, study(other));
    publish(List.of(createdByTarget, updatedByTarget, inTargetsStudy, unrelated));
  }

  private Integer study(User creator) {
    return studyDAO.insertStudy(
        "study " + UUID.randomUUID(),
        "description",
        "pi",
        null,
        List.of("Genomic"),
        true,
        creator.getUserId(),
        UUID.randomUUID());
  }

  private Integer dataset(User creator, Integer studyId) {
    Integer id =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(),
            creator.getUserId(),
            null,
            "{\"generalUse\": true}",
            dacId);
    datasetDAO.updateStudyId(id, studyId);
    return id;
  }

  private void publish(List<Integer> datasetIds) {
    jdbi.useTransaction(h -> DatasetPublication.publish(h, admin.getUserId(), datasetIds));
  }

  private String document(Integer datasetId) {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    "SELECT document::text FROM dataset_search_document WHERE dataset_id = :id")
                .bind("id", datasetId)
                .mapTo(String.class)
                .findOne()
                .orElse(null));
  }

  /** Whether the document holds the target's name, email or institution, as loaded. */
  private boolean holdsTarget(Integer datasetId) {
    String document = document(datasetId);
    String institution = institutionDAO.findInstitutionById(target.getInstitutionId()).getName();
    return document.contains(target.getDisplayName())
        || document.contains(target.getEmail())
        || document.contains(institution);
  }

  private void redact(UserServiceDAO dao) {
    dao.redactUser(target.getUserId(), admin.getUserId());
  }

  @Test
  void aRedactionRefreshesEachPublishedRowThatHoldsTheUser() {
    assertTrue(holdsTarget(createdByTarget));
    assertTrue(holdsTarget(updatedByTarget));
    assertTrue(holdsTarget(inTargetsStudy));
    String unrelatedDocument = document(unrelated);

    redact(new UserServiceDAO(jdbi, true));

    assertFalse(holdsTarget(createdByTarget));
    assertFalse(holdsTarget(updatedByTarget));
    assertFalse(holdsTarget(inTargetsStudy));
    assertEquals(unrelatedDocument, document(unrelated));
  }

  @Test
  void aRedactionDoesNotPublishARemovedDatasetAgain() {
    jdbi.useTransaction(
        h -> DatasetPublication.remove(h, admin.getUserId(), List.of(createdByTarget)));

    redact(new UserServiceDAO(jdbi, true));

    assertNull(document(createdByTarget));
    assertNull(datasetDAO.findDatasetById(createdByTarget).getIndexedDate());
  }

  /** An index removal through updateDatasetIndex clears indexed_date but leaves the row. */
  @Test
  void aRedactionDeletesTheRowLeftForAnUnpublishedDataset() {
    executeSql("UPDATE dataset SET indexed_date = NULL WHERE dataset_id = " + createdByTarget);
    assertTrue(holdsTarget(createdByTarget));

    redact(new UserServiceDAO(jdbi, true));

    assertNull(document(createdByTarget));
    assertNull(datasetDAO.findDatasetById(createdByTarget).getIndexedDate());
  }

  /** The row was left by an index removal, then another user became the dataset's updater. */
  @Test
  void aRedactionDeletesALeftRowWhoseLinkToTheUserChanged() {
    executeSql("UPDATE dataset SET indexed_date = NULL WHERE dataset_id = " + updatedByTarget);
    executeSql(
        "UPDATE dataset SET update_user_id = %d WHERE dataset_id = %d"
            .formatted(other.getUserId(), updatedByTarget));
    assertTrue(holdsTarget(updatedByTarget));

    redact(new UserServiceDAO(jdbi, true));

    assertNull(document(updatedByTarget));
  }

  /** The document value at {@code path}, such as {@code {study,dataSubmitterId}}. */
  private String field(Integer datasetId, String path) {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    "SELECT document #>> CAST(:path AS text[]) FROM dataset_search_document"
                        + " WHERE dataset_id = :id")
                .bind("path", path)
                .bind("id", datasetId)
                .mapTo(String.class)
                .one());
  }

  private void stripFromDocument(Integer datasetId, String key) {
    executeSql(
        "UPDATE dataset_search_document SET document = document - '%s' WHERE dataset_id = %d"
            .formatted(key, datasetId));
  }

  /** A row left by an index removal, whose dataset no longer links to the target. */
  private void leaveRowAfterTheCreatorChanged(Integer datasetId) {
    executeSql("UPDATE dataset SET indexed_date = NULL WHERE dataset_id = " + datasetId);
    executeSql(
        "UPDATE dataset SET create_user_id = %1$d, update_user_id = %1$d WHERE dataset_id = %2$d"
            .formatted(other.getUserId(), datasetId));
  }

  @Test
  void aRedactionFindsALeftRowByItsCreatorId() {
    leaveRowAfterTheCreatorChanged(createdByTarget);
    stripFromDocument(createdByTarget, "submitter");
    stripFromDocument(createdByTarget, "updateUser");
    assertEquals(String.valueOf(target.getUserId()), field(createdByTarget, "{createUserId}"));

    redact(new UserServiceDAO(jdbi, true));

    assertNull(document(createdByTarget));
  }

  @Test
  void aRedactionFindsALeftRowByItsSubmitter() {
    leaveRowAfterTheCreatorChanged(createdByTarget);
    stripFromDocument(createdByTarget, "createUserId");
    stripFromDocument(createdByTarget, "updateUser");
    assertEquals(String.valueOf(target.getUserId()), field(createdByTarget, "{submitter,userId}"));

    redact(new UserServiceDAO(jdbi, true));

    assertNull(document(createdByTarget));
  }

  @Test
  void aRedactionFindsALeftRowByItsStudySubmitter() {
    executeSql("UPDATE dataset SET indexed_date = NULL WHERE dataset_id = " + inTargetsStudy);
    datasetDAO.updateStudyId(inTargetsStudy, study(other));
    assertEquals(
        String.valueOf(target.getUserId()), field(inTargetsStudy, "{study,dataSubmitterId}"));

    redact(new UserServiceDAO(jdbi, true));

    assertNull(document(inTargetsStudy));
  }

  @Test
  void aRedactionWritesNoRowWhileTheWritesAreOff() {
    redact(new UserServiceDAO(jdbi));

    assertTrue(holdsTarget(createdByTarget));
    assertTrue(holdsTarget(updatedByTarget));
    assertTrue(holdsTarget(inTargetsStudy));
    assertEquals(
        "redacted", userDAO.findUserById(target.getUserId()).getDisplayName(), "still redacts");
  }

  @Test
  void aFailedRowWriteRollsBackTheRedaction() {
    executeSql(
        """
        CREATE OR REPLACE FUNCTION fail_search_row_write() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN RAISE EXCEPTION 'search row write failed'; END $$;
        DROP TRIGGER IF EXISTS fail_search_row_write ON dataset_search_document;
        CREATE TRIGGER fail_search_row_write BEFORE INSERT OR UPDATE ON dataset_search_document
            FOR EACH ROW EXECUTE FUNCTION fail_search_row_write();
        """);
    UserServiceDAO writesOn = new UserServiceDAO(jdbi, true);
    try {
      RuntimeException e = assertThrows(RuntimeException.class, () -> redact(writesOn));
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

    assertEquals(target.getEmail(), userDAO.findUserById(target.getUserId()).getEmail());
    assertTrue(holdsTarget(createdByTarget));
  }
}
