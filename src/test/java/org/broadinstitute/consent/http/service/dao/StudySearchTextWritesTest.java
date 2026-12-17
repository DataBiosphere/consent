package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.models.User;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The indexed text of a study is written once, and stays while one of its datasets has a row. */
class StudySearchTextWritesTest extends DAOTestHelper {

  private DatasetServiceDAO serviceDAO;
  private User user;
  private Integer studyId;
  private Integer first;
  private Integer second;

  @BeforeEach
  void setUp() {
    serviceDAO = new DatasetServiceDAO(jdbi, true);
    user = createUser();
    studyId = insertStudy("Example Investigator");
    first = insertDataset(studyId);
    second = insertDataset(studyId);
  }

  private Integer insertStudy(String piName) {
    return studyDAO.insertStudy(
        "study " + UUID.randomUUID(),
        "description",
        piName,
        null,
        List.of("Genomic"),
        true,
        user.getUserId(),
        UUID.randomUUID());
  }

  private Integer insertDataset(Integer study) {
    Integer id =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(), user.getUserId(), null, "{\"generalUse\": true}", null);
    datasetDAO.updateStudyId(id, study);
    return id;
  }

  private void publish(Integer... ids) {
    jdbi.useTransaction(h -> DatasetPublication.publish(h, user.getUserId(), List.of(ids)));
  }

  private void remove(Integer id) {
    serviceDAO.removeFromLibrary(id, user.getUserId());
  }

  /** The studies of the matching text rows: a study is in the list once for each row. */
  private List<Integer> matches(String fieldPath, String text) {
    return jdbi.withHandle(
        h ->
            h.select(
                    """
                    SELECT study_id FROM study_search_text
                    WHERE field_path = ? AND search_vector @@ dataset_phrase_prefix_query(?)
                    """,
                    fieldPath,
                    text)
                .mapTo(Integer.class)
                .list());
  }

  private boolean hasText(Integer study) {
    return matches("study.description", "description").contains(study);
  }

  @Test
  void theTextOfAStudyIsWrittenOnceAndReplaced() {
    String json = PropertyType.Json.toString();
    studyDAO.insertStudyProperty(
        studyId, "data", json, "{\"tags\": [\"first tag\", \"second tag\"]}");
    studyDAO.insertStudyProperty(
        studyId, "models", json, "[{\"maintainer\": {\"name\": \"Model Owner\"}}]");

    publish(first, second);
    assertEquals(List.of(studyId), matches("study.piName", "example inv"));
    executeSql("UPDATE study SET pi_name = 'Other Person' WHERE study_id = " + studyId);
    publish(second);

    assertEquals(List.of(), matches("study.piName", "example"));
    assertEquals(List.of(studyId), matches("study.piName", "other per"));
    assertEquals(List.of(studyId), matches("study.data.tags", "second ta"));
    assertEquals(List.of(), matches("study.data.tags", "tag second"));
    assertEquals(List.of(studyId), matches("study.assets.models.maintainer.name", "model own"));
  }

  @Test
  void theTextStaysUntilTheLastDatasetIsRemoved() {
    publish(first, second);
    remove(first);
    assertTrue(hasText(studyId));
    remove(second);
    assertFalse(hasText(studyId));
  }

  @Test
  void aDeleteOfTheLastPublishedDatasetOrOfTheStudyDeletesTheText() {
    publish(first);
    serviceDAO.deleteDataset(datasetDAO.findDatasetById(first), user.getUserId());
    assertFalse(hasText(studyId));

    publish(second);
    serviceDAO.deleteStudy(
        studyDAO.findStudyById(studyId), List.of(datasetDAO.findDatasetById(second)), user);
    assertFalse(hasText(studyId));
  }

  @Test
  void aDeleteWhileTheWritesAreOffStillDeletesTheText() {
    publish(first, second);
    assertTrue(hasText(studyId));
    new DatasetServiceDAO(jdbi, false)
        .deleteStudy(
            studyDAO.findStudyById(studyId),
            List.of(datasetDAO.findDatasetById(first), datasetDAO.findDatasetById(second)),
            user);
    assertFalse(hasText(studyId));
  }

  @Test
  void aConversionIntoAnotherStudyMovesTheText() {
    Integer target = insertStudy("Target Investigator");
    publish(first);

    serviceDAO.convertDatasetToStudy(
        first,
        target,
        null,
        () -> {
          datasetDAO.updateStudyId(first, target);
          return target;
        });

    assertFalse(hasText(studyId));
    assertEquals(List.of(target), matches("study.piName", "target inv"));
  }

  /** Runs the write while a publish of the dataset is open, and checks that it waits for it. */
  private void duringAPublishOf(Integer datasetId, Runnable write) {
    CompletableFuture<Void> other;
    try (Handle publisher = jdbi.open()) {
      publisher.begin();
      DatasetPublication.publish(publisher, user.getUserId(), List.of(datasetId));
      other = CompletableFuture.runAsync(write);
      DatasetPublicationTest.awaitABlockedSession(jdbi, publisher);
      publisher.commit();
    }
    other.orTimeout(10, TimeUnit.SECONDS).join();
  }

  @Test
  void concurrentWritesOfAStudyLeaveOneCopy() {
    // The text exists, so the second publish waits for its lock and not for a new key.
    publish(first);
    duringAPublishOf(first, () -> publish(second));
    assertEquals(List.of(studyId), matches("study.piName", "example inv"));

    remove(second);
    duringAPublishOf(second, () -> remove(first));
    assertEquals(List.of(studyId), matches("study.piName", "example inv"));
  }

  /** The study row stays free, so a publish cannot deadlock with a study edit that holds it. */
  @Test
  void aPublishDoesNotWaitForTheStudyRow() {
    try (Handle editor = jdbi.open()) {
      editor.begin();
      editor.execute("SELECT 1 FROM study WHERE study_id = ? FOR UPDATE", studyId);

      CompletableFuture.runAsync(() -> publish(first)).orTimeout(10, TimeUnit.SECONDS).join();
      editor.rollback();
    }
    assertTrue(hasText(studyId));
  }
}
