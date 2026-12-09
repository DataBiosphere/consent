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
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.DatasetInsert;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO.StudyInsert;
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
}
