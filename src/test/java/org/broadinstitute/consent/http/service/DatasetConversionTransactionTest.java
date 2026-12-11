package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.List;
import java.util.UUID;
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
import org.broadinstitute.consent.http.models.DataUseBuilder;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.StudyConversion;
import org.broadinstitute.consent.http.models.User;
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
        .synchronizeDatasetInESIndex(any(), anyBoolean());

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
}
