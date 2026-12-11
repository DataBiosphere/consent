package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import jakarta.ws.rs.NotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.LockedDataset;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyConversion;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.dao.DatasetPublication;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DatasetConversionTransactionTest extends DAOTestHelper {

  private DatasetService datasetService;
  private ElasticSearchService elasticSearchService;
  private User admin;
  private Integer dacId;
  private Integer datasetId;
  private String datasetName;

  /** A controlled-access dataset in a DAC that is in no study. */
  @BeforeEach
  void setUp() {
    elasticSearchService = mock(ElasticSearchService.class);
    datasetService =
        new DatasetService(
            jdbi,
            new DatasetServiceDAO(jdbi),
            elasticSearchService,
            mock(EmailService.class),
            mock(OntologyService.class));
    admin = createUserWithRole(UserRoles.ADMIN.getRoleId());
    dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", admin.getUserId());
    datasetName = "dataset " + UUID.randomUUID();
    datasetId =
        datasetDAO.insertDataset(
            datasetName, admin.getUserId(), null, "{\"generalUse\": true}", dacId);
    executeSql(
        """
        INSERT INTO dataset_property (dataset_id, property_key, schema_property, property_value,
            property_type, create_date)
        VALUES (%d, 1, 'accessManagement', 'controlled', 'String', NOW())
        """
            .formatted(datasetId));
  }

  private StudyConversion conversion(String studyName) {
    StudyConversion conversion = new StudyConversion();
    conversion.setName(studyName);
    conversion.setDescription("description");
    conversion.setDataTypes(List.of("Genomic"));
    conversion.setPiName("pi");
    conversion.setPublicVisibility(true);
    conversion.setDacId(
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", admin.getUserId()));
    conversion.setDatasetName("converted " + UUID.randomUUID());
    conversion.setSpecies("Homo sapiens");
    conversion.setDataUse(new DataUseBuilder().setHmbResearch(true).build());
    return conversion;
  }

  @Test
  void aFailedStepRollsBackTheWholeConversion() {
    String studyName = "study " + UUID.randomUUID();
    StudyConversion conversion = conversion(studyName);
    Dataset dataset = datasetDAO.findDatasetById(datasetId);
    executeSql(
        """
        CREATE OR REPLACE FUNCTION fail_property_write() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN RAISE EXCEPTION 'property write failed'; END $$;
        DROP TRIGGER IF EXISTS fail_property_write ON dataset_property;
        CREATE TRIGGER fail_property_write BEFORE INSERT OR UPDATE ON dataset_property
            FOR EACH ROW WHEN (NEW.dataset_id = %d) EXECUTE FUNCTION fail_property_write();
        """
            .formatted(datasetId));
    try {
      RuntimeException e =
          assertThrows(
              RuntimeException.class,
              () -> datasetService.convertDatasetToStudy(admin, dataset, conversion));
      assertTrue(
          ExceptionUtils.getThrowableList(e).stream()
              .anyMatch(t -> String.valueOf(t.getMessage()).contains("property write failed")));
    } finally {
      executeSql(
          """
          DROP TRIGGER IF EXISTS fail_property_write ON dataset_property;
          DROP FUNCTION IF EXISTS fail_property_write();
          """);
    }

    Dataset after = datasetDAO.findDatasetById(datasetId);
    assertNull(studyDAO.findStudyByName(studyName));
    assertNull(after.getStudyId());
    assertEquals(dacId, after.getDacId());
    assertEquals(datasetName, after.getName());
    assertEquals(dataset.getDataUse().toString(), after.getDataUse().toString());
    verifyNoInteractions(elasticSearchService);
  }

  @Test
  void theIndexSyncSeesTheWholeCommittedConversion() {
    StudyConversion conversion = conversion("study " + UUID.randomUUID());
    AtomicReference<String> committedSpecies = new AtomicReference<>();
    doAnswer(
            invocation -> {
              try (Handle other = jdbi.open()) {
                committedSpecies.set(
                    other
                        .createQuery(
                            """
                            SELECT dp.property_value
                            FROM dataset_property dp
                            JOIN dictionary d ON d.key_id = dp.property_key
                            WHERE dp.dataset_id = :id AND d.key = 'Species'
                            """)
                        .bind("id", datasetId)
                        .mapTo(String.class)
                        .findOne()
                        .orElse(null));
              }
              return null;
            })
        .when(elasticSearchService)
        .indexStudy(any());

    datasetService.convertDatasetToStudy(admin, datasetDAO.findDatasetById(datasetId), conversion);

    assertEquals("Homo sapiens", committedSpecies.get());
  }

  @Test
  void withSearchRowWritesTheConversionLocksTheDacBeforeTheDataset() throws Exception {
    DatasetService searchRowService =
        new DatasetService(
            jdbi,
            new DatasetServiceDAO(jdbi, true),
            elasticSearchService,
            mock(EmailService.class),
            mock(OntologyService.class));
    StudyConversion conversion = conversion("study " + UUID.randomUUID());
    Dataset dataset = datasetDAO.findDatasetById(datasetId);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (Handle dacDelete = jdbi.open()) {
      dacDelete.begin();
      dacDelete.execute("SELECT dac_id FROM dac WHERE dac_id = ? FOR NO KEY UPDATE", dacId);
      Future<?> conversionRun =
          executor.submit(() -> searchRowService.convertDatasetToStudy(admin, dataset, conversion));
      awaitALockWait();

      // Shorter than deadlock_timeout, so a conversion that holds the dataset fails here.
      dacDelete.execute("SET LOCAL lock_timeout = '500ms'");
      assertEquals(
          List.of(datasetId),
          dacDelete.attach(DatasetSearchDocumentDAO.class).lockDatasets(List.of(datasetId)).stream()
              .map(LockedDataset::datasetId)
              .toList());
      dacDelete.rollback();
      conversionRun.get(10, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }
    assertEquals(conversion.getDacId(), datasetDAO.findDatasetById(datasetId).getDacId());
  }

  private void awaitALockWait() {
    for (int attempt = 0; attempt < 100; attempt++) {
      int waiting =
          jdbi.withHandle(
              handle ->
                  handle
                      .createQuery(
                          """
                          SELECT count(*) FROM pg_stat_activity
                          WHERE datname = current_database() AND wait_event_type = 'Lock'
                          """)
                      .mapTo(Integer.class)
                      .one());
      if (waiting > 0) {
        return;
      }
      jdbi.useHandle(handle -> handle.execute("SELECT pg_sleep(0.05)"));
    }
    fail("the conversion never waited on a lock");
  }

  private DatasetService withSearchRows() {
    return new DatasetService(
        jdbi,
        new DatasetServiceDAO(jdbi, true),
        elasticSearchService,
        mock(EmailService.class),
        mock(OntologyService.class));
  }

  private void publish(Integer id) {
    jdbi.useTransaction(h -> DatasetPublication.publish(h, admin.getUserId(), List.of(id)));
  }

  private String document(Integer id) {
    try (Handle other = jdbi.open()) {
      return other
          .createQuery("SELECT document::text FROM dataset_search_document WHERE dataset_id = :id")
          .bind("id", id)
          .mapTo(String.class)
          .findOne()
          .orElse(null);
    }
  }

  /** A published dataset in a study with the name; returns the dataset id. */
  private Integer publishedDatasetInStudy(String studyName) {
    Integer studyId =
        studyDAO.insertStudy(
            studyName,
            "description",
            "pi",
            null,
            List.of("Genomic"),
            true,
            admin.getUserId(),
            UUID.randomUUID());
    Integer siblingId =
        datasetDAO.insertDataset(
            "sibling " + UUID.randomUUID(),
            admin.getUserId(),
            null,
            "{\"generalUse\": true}",
            dacId);
    datasetDAO.updateStudyId(siblingId, studyId);
    publish(siblingId);
    return siblingId;
  }

  @Test
  void aConversionIntoAStudyRefreshesTheRowsOfItsDatasets() {
    String studyName = "study " + UUID.randomUUID();
    Integer siblingId = publishedDatasetInStudy(studyName);
    publish(datasetId);
    StudyConversion conversion = conversion(studyName);
    conversion.setDescription("converted description");

    withSearchRows()
        .convertDatasetToStudy(admin, datasetDAO.findDatasetById(datasetId), conversion);

    assertTrue(document(siblingId).contains("converted description"));
    assertTrue(document(datasetId).contains(conversion.getDatasetName()));
  }

  @Test
  void aConversionWritesNoRowForAnUnpublishedDataset() {
    withSearchRows()
        .convertDatasetToStudy(
            admin, datasetDAO.findDatasetById(datasetId), conversion("study " + UUID.randomUUID()));

    assertNull(document(datasetId));
  }

  @Test
  void aFailedRowWriteRollsBackTheConversion() {
    publish(datasetId);
    String studyName = "study " + UUID.randomUUID();
    StudyConversion conversion = conversion(studyName);
    Dataset dataset = datasetDAO.findDatasetById(datasetId);
    DatasetService service = withSearchRows();
    executeSql(
        """
        CREATE OR REPLACE FUNCTION fail_search_row_write() RETURNS trigger LANGUAGE plpgsql AS $$
        BEGIN RAISE EXCEPTION 'search row write failed'; END $$;
        DROP TRIGGER IF EXISTS fail_search_row_write ON dataset_search_document;
        CREATE TRIGGER fail_search_row_write BEFORE INSERT OR UPDATE ON dataset_search_document
            FOR EACH ROW EXECUTE FUNCTION fail_search_row_write();
        """);
    try {
      RuntimeException e =
          assertThrows(
              RuntimeException.class,
              () -> service.convertDatasetToStudy(admin, dataset, conversion));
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

    assertNull(studyDAO.findStudyByName(studyName));
    assertNull(datasetDAO.findDatasetById(datasetId).getStudyId());
  }

  @Test
  void aConversionWaitsForItsTargetStudyWhileTheWritesAreOff() throws Exception {
    String studyName = "study " + UUID.randomUUID();
    Integer targetStudyId =
        datasetDAO.findDatasetById(publishedDatasetInStudy(studyName)).getStudyId();
    Dataset dataset = datasetDAO.findDatasetById(datasetId);
    StudyConversion conversion = conversion(studyName);
    CompletableFuture<Study> write;
    try (Handle blocker = jdbi.open()) {
      blocker.begin();
      blocker.execute("SELECT 1 FROM study WHERE study_id = ? FOR KEY SHARE", targetStudyId);
      write =
          CompletableFuture.supplyAsync(
              () -> datasetService.convertDatasetToStudy(admin, dataset, conversion));
      awaitABlockedSession(blocker);
      assertFalse(write.isDone());
      blocker.rollback();
    }

    assertEquals(targetStudyId, write.get(10, TimeUnit.SECONDS).getStudyId());
  }

  @Test
  void aConversionOfADatasetThatIsGoneIsNotFoundWhileTheWritesAreOff() {
    DatasetServiceDAO writesOff = new DatasetServiceDAO(jdbi);
    AtomicReference<Boolean> wrote = new AtomicReference<>(false);

    assertThrows(
        NotFoundException.class,
        () ->
            writesOff.convertDatasetToStudy(
                -1,
                null,
                null,
                () -> {
                  wrote.set(true);
                  return null;
                }));
    assertFalse(wrote.get());
  }

  @Test
  void aConversionIntoAnotherStudyThanItsTargetIsAConflict() {
    Integer targetStudyId =
        datasetDAO
            .findDatasetById(publishedDatasetInStudy("study " + UUID.randomUUID()))
            .getStudyId();
    Integer emptyStudyId =
        studyDAO.insertStudy(
            "empty " + UUID.randomUUID(),
            "description",
            "pi",
            null,
            List.of("Genomic"),
            true,
            admin.getUserId(),
            UUID.randomUUID());
    DatasetServiceDAO serviceDAO = new DatasetServiceDAO(jdbi, true);

    assertThrows(
        ConsentConflictException.class,
        () ->
            serviceDAO.convertDatasetToStudy(
                datasetId,
                targetStudyId,
                null,
                () -> {
                  datasetDAO.updateStudyId(datasetId, emptyStudyId);
                  return emptyStudyId;
                }));
    assertNull(datasetDAO.findDatasetById(datasetId).getStudyId());
  }

  @Test
  void aConversionIntoAStudyItDidNotLockIsAConflict() {
    Integer siblingId = publishedDatasetInStudy("study " + UUID.randomUUID());
    Integer unlockedStudyId = datasetDAO.findDatasetById(siblingId).getStudyId();
    DatasetServiceDAO serviceDAO = new DatasetServiceDAO(jdbi, true);

    assertThrows(
        ConsentConflictException.class,
        () ->
            serviceDAO.convertDatasetToStudy(
                datasetId,
                null,
                null,
                () -> {
                  datasetDAO.updateStudyId(datasetId, unlockedStudyId);
                  return unlockedStudyId;
                }));
    assertNull(datasetDAO.findDatasetById(datasetId).getStudyId());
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
    throw new AssertionError("The conversion never waited for the study lock");
  }
}
