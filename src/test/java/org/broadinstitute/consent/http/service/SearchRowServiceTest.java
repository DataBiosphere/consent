package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.SearchRowCheck;
import org.broadinstitute.consent.http.models.SearchRowRebuild;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.dao.DatasetPublication;
import org.broadinstitute.consent.http.service.dao.SearchRowServiceDAO;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class SearchRowServiceTest extends DAOTestHelper {

  private User admin;
  private Integer dacId;

  @BeforeEach
  void setUp() {
    admin = createUser();
    dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", admin.getUserId());
  }

  private SearchRowService service(boolean writes) {
    return new SearchRowService(jdbi, new SearchRowServiceDAO(jdbi), writes);
  }

  private Integer dataset() {
    return datasetDAO.insertDataset(
        "dataset " + UUID.randomUUID(), admin.getUserId(), null, "{\"generalUse\": true}", dacId);
  }

  private void publish(Integer datasetId) {
    jdbi.useTransaction(h -> DatasetPublication.publish(h, admin.getUserId(), List.of(datasetId)));
  }

  /** Published without a row, as before the first fill. */
  private Integer publishedWithoutRow() {
    Integer id = dataset();
    executeSql("UPDATE dataset SET indexed_date = now() WHERE dataset_id = " + id);
    return id;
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

  @Test
  void theCheckListsEachMissingAndExtraRow() {
    Integer published = dataset();
    publish(published);
    Integer missing = publishedWithoutRow();
    Integer extra = dataset();
    publish(extra);
    executeSql("UPDATE dataset SET indexed_date = NULL WHERE dataset_id = " + extra);
    dataset();

    assertEquals(
        new SearchRowCheck(List.of(missing), List.of(extra), List.of()), service(true).check());
  }

  @Test
  void theCheckListsARowWithoutSearchText() {
    Integer withoutText = dataset();
    publish(withoutText);
    assertEquals(new SearchRowCheck(List.of(), List.of(), List.of()), service(true).check());
    executeSql("DELETE FROM dataset_search_text WHERE dataset_id = " + withoutText);
    assertNotNull(document(withoutText));

    assertEquals(
        new SearchRowCheck(List.of(withoutText), List.of(), List.of()), service(true).check());
  }

  @Test
  void theCheckListsARowWithoutTheTextOfItsStudy() {
    Integer withoutText = dataset();
    Integer studyId =
        studyDAO.insertStudy(
            "study", "text", "pi", null, List.of(), true, admin.getUserId(), UUID.randomUUID());
    datasetDAO.updateStudyId(withoutText, studyId);
    publish(withoutText);
    assertEquals(new SearchRowCheck(List.of(), List.of(), List.of()), service(true).check());
    executeSql("DELETE FROM study_search");

    assertEquals(
        new SearchRowCheck(List.of(withoutText), List.of(), List.of()), service(true).check());
  }

  @Test
  void theCheckOfAnEmptyTableIsEmpty() {
    dataset();

    assertEquals(new SearchRowCheck(List.of(), List.of(), List.of()), service(true).check());
  }

  @Test
  void aRebuildFillsAndRefreshesThePublishedRowsOnly() {
    Integer missing = publishedWithoutRow();
    Integer stale = dataset();
    publish(stale);
    executeSql("UPDATE dataset SET name = 'renamed' WHERE dataset_id = " + stale);
    Integer unpublished = dataset();

    SearchRowRebuild result = service(true).rebuild(admin, 0, 10);

    assertEquals(new SearchRowRebuild(2, List.of(), List.of(), null), result);
    assertTrue(document(missing).contains("\"datasetId\": " + missing));
    assertTrue(document(stale).contains("renamed"));
    assertNull(document(unpublished));
    assertNull(datasetDAO.findDatasetById(unpublished).getIndexedDate());
    assertEquals(new SearchRowCheck(List.of(), List.of(), List.of()), service(true).check());
  }

  @Test
  void aRebuildDeletesTheTextOfAStudyWithoutRows() {
    Integer datasetId = dataset();
    Integer studyId =
        studyDAO.insertStudy(
            "study", "text", "pi", null, List.of(), true, admin.getUserId(), UUID.randomUUID());
    datasetDAO.updateStudyId(datasetId, studyId);
    publish(datasetId);
    assertTrue(countRows("SELECT count(*) FROM study_search_text") > 0);
    executeSql("DELETE FROM dataset_search_document");
    executeSql("UPDATE dataset SET indexed_date = NULL");
    assertEquals(new SearchRowCheck(List.of(), List.of(), List.of(studyId)), service(true).check());

    service(true).rebuild(admin, 0, 10);

    assertEquals(0, countRows("SELECT count(*) FROM study_search_text"));
    assertEquals(new SearchRowCheck(List.of(), List.of(), List.of()), service(true).check());
  }

  private int countRows(String sql) {
    return jdbi.withHandle(h -> h.createQuery(sql).mapTo(Integer.class).one());
  }

  @Test
  void aRebuildPagesByDatasetId() {
    Integer first = publishedWithoutRow();
    Integer second = publishedWithoutRow();

    SearchRowRebuild page = service(true).rebuild(admin, 0, 1);
    assertEquals(new SearchRowRebuild(1, List.of(), List.of(), first), page);
    assertNull(document(second));

    page = service(true).rebuild(admin, page.nextAfterDatasetId(), 1);
    assertEquals(new SearchRowRebuild(1, List.of(), List.of(), null), page);
    assertTrue(document(second).contains("\"datasetId\": " + second));
  }

  @Test
  void aRebuildCanRunAgain() {
    publishedWithoutRow();
    Integer id = publishedWithoutRow();
    service(true).rebuild(admin, 0, 10);
    String before = document(id);

    assertEquals(
        new SearchRowRebuild(2, List.of(), List.of(), null), service(true).rebuild(admin, 0, 10));
    assertEquals(before, document(id));
  }

  @Test
  void aFailedDatasetIsReportedAndThePageGoesOn() {
    Integer failing = publishedWithoutRow();
    Integer other = publishedWithoutRow();
    executeSql(
        """
        CREATE OR REPLACE FUNCTION fail_search_row_write() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN
          IF NEW.dataset_id = %d THEN RAISE EXCEPTION 'search row write failed'; END IF;
          RETURN NEW;
        END $$;
        DROP TRIGGER IF EXISTS fail_search_row_write ON dataset_search_document;
        CREATE TRIGGER fail_search_row_write BEFORE INSERT OR UPDATE ON dataset_search_document
            FOR EACH ROW EXECUTE FUNCTION fail_search_row_write();
        """
            .formatted(failing));
    SearchRowRebuild result;
    try {
      result = service(true).rebuild(admin, 0, 10);
    } finally {
      executeSql(
          """
          DROP TRIGGER IF EXISTS fail_search_row_write ON dataset_search_document;
          DROP FUNCTION IF EXISTS fail_search_row_write();
          """);
    }

    assertEquals(1, result.rebuilt());
    assertEquals(
        List.of(new SearchRowRebuild.Failure(failing, 500, "Unexpected error; see the server log")),
        result.failed());
    assertNull(document(failing));
    assertTrue(document(other).contains("\"datasetId\": " + other));
  }

  @Test
  void aRebuildNeedsAPositiveLimit() {
    SearchRowService service = service(true);
    assertThrows(IllegalArgumentException.class, () -> service.rebuild(admin, 0, 0));
  }

  @Test
  void aRebuildIsRefusedWhileTheWritesAreOff() {
    Integer id = publishedWithoutRow();

    assertThrows(ConsentConflictException.class, () -> service(false).rebuild(admin, 0, 10));
    assertNull(document(id));
  }

  /** The outcomes that a real database gives only under a race, from a stubbed rebuild. */
  @Test
  void aRebuildReportsSkippedAndRetryableDatasets() {
    Integer skipped = publishedWithoutRow();
    Integer dacChanged = publishedWithoutRow();
    Integer deadlocked = publishedWithoutRow();
    SearchRowServiceDAO serviceDAO = mock(SearchRowServiceDAO.class);
    when(serviceDAO.rebuild(skipped)).thenReturn(false);
    when(serviceDAO.rebuild(dacChanged))
        .thenThrow(new ConsentConflictException("The DAC of a dataset changed during the update"));
    when(serviceDAO.rebuild(deadlocked))
        .thenThrow(
            new UnableToExecuteStatementException(
                new SQLException("deadlock detected", "40P01"), null));

    SearchRowRebuild result = new SearchRowService(jdbi, serviceDAO, true).rebuild(admin, 0, 10);

    assertEquals(List.of(skipped), result.skipped());
    assertEquals(
        List.of(
            new SearchRowRebuild.Failure(
                dacChanged, 409, "The DAC of a dataset changed during the update"),
            new SearchRowRebuild.Failure(
                deadlocked, 409, "Another change held the same data; run the page again")),
        result.failed());
  }
}
