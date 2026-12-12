package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.DacDatasetExternalizationRequest;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.broadinstitute.consent.http.service.dao.DacServiceDAO.Externalization;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.mapper.reflect.ConstructorMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The search row writes of a conversion of DAC datasets to external (design 4.1b, row 12). */
class DacSearchRowWritesTest extends DAOTestHelper {

  public record Row(
      String accessManagement, Integer dacId, String soApprovalModel, Boolean instantApproval) {}

  private static final DacDatasetExternalizationRequest CONVERT =
      new DacDatasetExternalizationRequest("policy update", false, true, true, null);
  private static final DacDatasetExternalizationRequest DRY_RUN =
      new DacDatasetExternalizationRequest("policy update", true, true, true, null);

  private DacServiceDAO serviceDAO;
  private User user;
  private Integer dacId;
  private Integer datasetId;

  /**
   * A controlled dataset with a general research use, in a DAC that requires the approval of a
   * signing official and that approves general research use requests. The dataset is not published.
   */
  @BeforeEach
  void setUp() {
    serviceDAO = new DacServiceDAO(jdbi, true);
    user = createUser();
    dacId =
        dacDAO.createDac("dac " + randomAlphabetic(10), "description", "email", user.getUserId());
    datasetId = insertControlledDataset();
    enableRule(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL);
    enableRule(DACAutomationRuleType.GRU_V1);
  }

  private Integer insertControlledDataset() {
    Integer id =
        datasetDAO.insertDataset(
            "dataset " + randomAlphabetic(10),
            user.getUserId(),
            null,
            "{\"generalUse\": true}",
            dacId);
    Integer keyId = datasetDAO.getDictionaryTerms().getFirst().getKeyId();
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    """
                    INSERT INTO dataset_property
                        (dataset_id, property_key, schema_property, property_value, property_type,
                         create_date)
                    VALUES (:datasetId, :keyId, 'accessManagement', 'controlled', 'string', now())
                    """)
                .bind("datasetId", id)
                .bind("keyId", keyId)
                .execute());
    return id;
  }

  private void enableRule(DACAutomationRuleType type) {
    Integer ruleId =
        dacAutomationRuleDAO.findAll().stream()
            .filter(rule -> rule.ruleType() == type)
            .findFirst()
            .orElseThrow()
            .id();
    dacAutomationRuleDAO.auditedInsertDACRuleSetting(dacId, ruleId, user.getUserId());
  }

  private void publish(Integer id) {
    jdbi.useTransaction(h -> DatasetPublication.publish(h, user.getUserId(), List.of(id)));
  }

  private void remove(Integer id) {
    jdbi.useTransaction(h -> DatasetPublication.remove(h, user.getUserId(), List.of(id)));
  }

  private Optional<Row> row(Integer id) {
    return jdbi.withHandle(
        h ->
            h.registerRowMapper(ConstructorMapper.factory(Row.class))
                .createQuery(
                    """
                    SELECT access_management, dac_id, so_approval_model, instant_approval
                    FROM dataset_search_document WHERE dataset_id = :id
                    """)
                .bind("id", id)
                .mapTo(Row.class)
                .findOne());
  }

  private Row inTheDac() {
    return new Row("controlled", dacId, "PER_REQUEST", true);
  }

  private static Row converted() {
    return new Row("external", null, "PRE_AUTHORIZED", false);
  }

  @Test
  void aConversionRefreshesThePublishedRow() {
    publish(datasetId);
    assertEquals(inTheDac(), row(datasetId).orElseThrow());

    Externalization result =
        serviceDAO.convertDacDatasetsToExternal(dacId, user.getUserId(), CONVERT);

    assertEquals(converted(), row(datasetId).orElseThrow());
    assertEquals(List.of(datasetId), result.indexIds());
    assertEquals(1, result.response().datasetsConvertedToExternal());
  }

  @Test
  void aConversionRefreshesEachPublishedDatasetOfTheDac() {
    Integer second = insertControlledDataset();
    publish(datasetId);
    publish(second);

    Externalization result =
        serviceDAO.convertDacDatasetsToExternal(dacId, user.getUserId(), CONVERT);

    assertEquals(converted(), row(datasetId).orElseThrow());
    assertEquals(converted(), row(second).orElseThrow());
    assertEquals(List.of(datasetId, second), result.indexIds());
  }

  @Test
  void aConversionDoesNotPublishARemovedDatasetAgain() {
    Integer removed = insertControlledDataset();
    publish(datasetId);
    publish(removed);
    remove(removed);

    Externalization result =
        serviceDAO.convertDacDatasetsToExternal(dacId, user.getUserId(), CONVERT);

    assertNull(datasetDAO.findDatasetById(removed).getDacId());
    assertTrue(row(removed).isEmpty());
    assertNull(datasetDAO.findDatasetById(removed).getIndexedDate());
    assertEquals(List.of(datasetId), result.indexIds());
    assertEquals(2, result.response().datasetsConvertedToExternal());
  }

  @Test
  void aDryRunWritesNoRow() {
    publish(datasetId);

    Externalization result =
        serviceDAO.convertDacDatasetsToExternal(dacId, user.getUserId(), DRY_RUN);

    assertEquals(inTheDac(), row(datasetId).orElseThrow());
    assertEquals(List.of(), result.indexIds());
    assertEquals(1, result.response().datasetsConvertedToExternal());
  }

  @Test
  void aConversionWritesNoRowWhileTheWritesAreOff() {
    Integer removed = insertControlledDataset();
    publish(datasetId);
    publish(removed);
    remove(removed);

    Externalization result =
        new DacServiceDAO(jdbi).convertDacDatasetsToExternal(dacId, user.getUserId(), CONVERT);

    assertNull(datasetDAO.findDatasetById(datasetId).getDacId());
    assertEquals(inTheDac(), row(datasetId).orElseThrow());
    assertTrue(row(removed).isEmpty());
    // Elasticsearch gets each converted dataset, as before the search rows.
    assertEquals(List.of(datasetId, removed), result.indexIds());
  }

  /**
   * The lock order is the DAC, then the datasets by id. A rule toggle holds the DAC and then locks
   * the datasets, so a conversion that held a dataset while it waited for the DAC would deadlock.
   */
  @Test
  void aConversionWaitsForTheDacBeforeItLocksADataset() throws Exception {
    publish(datasetId);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (Handle toggle = jdbi.open()) {
      toggle.begin();
      DatasetSearchDocumentDAO searchDAO = toggle.attach(DatasetSearchDocumentDAO.class);
      toggle.execute("SELECT dac_id FROM dac WHERE dac_id = ? FOR NO KEY UPDATE", dacId);
      Future<Externalization> conversion =
          executor.submit(
              () -> serviceDAO.convertDacDatasetsToExternal(dacId, user.getUserId(), CONVERT));
      awaitALockWait();

      // Shorter than deadlock_timeout, so a conversion that holds the dataset fails here.
      toggle.execute("SET LOCAL lock_timeout = '500ms'");
      assertEquals(1, searchDAO.lockDatasets(List.of(datasetId)).size());
      toggle.commit();
      assertEquals(List.of(datasetId), conversion.get(10, TimeUnit.SECONDS).indexIds());
    } finally {
      executor.shutdownNow();
    }
    assertEquals(converted(), row(datasetId).orElseThrow());
  }

  /**
   * The conversion reads the datasets of the DAC before it has their locks. A dataset that joins
   * the DAC in that time is not in the list that the conversion locked, so the conversion reads the
   * list again and fails. ({@code lockForWrite} finds a dataset that leaves the DAC.)
   */
  @Test
  void aConversionFailsWhenADatasetJoinsTheDacBeforeItsLocks() {
    publish(datasetId);
    Integer joiner = insertControlledDataset();
    executeSql("UPDATE dataset SET dac_id = NULL WHERE dataset_id = " + joiner);
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (Handle writer = jdbi.open()) {
      writer.begin();
      writer.attach(DatasetSearchDocumentDAO.class).lockDatasets(List.of(datasetId));
      Future<Externalization> conversion =
          executor.submit(
              () -> serviceDAO.convertDacDatasetsToExternal(dacId, user.getUserId(), CONVERT));
      awaitALockWait();
      writer.execute("UPDATE dataset SET dac_id = ? WHERE dataset_id = ?", dacId, joiner);
      writer.commit();

      ExecutionException e =
          assertThrows(ExecutionException.class, () -> conversion.get(10, TimeUnit.SECONDS));
      assertInstanceOf(ConsentConflictException.class, e.getCause());
      assertEquals(
          "The datasets of the DAC changed during the conversion", e.getCause().getMessage());
    } finally {
      executor.shutdownNow();
    }
    // Nothing of the conversion commits: no property change and no row refresh.
    assertEquals(inTheDac(), row(datasetId).orElseThrow());
    assertEquals(
        List.of("controlled", "controlled"),
        jdbi.withHandle(
            h ->
                h.createQuery(
                        """
                        SELECT property_value FROM dataset_property
                        WHERE dataset_id IN (:id, :joiner)
                          AND schema_property = 'accessManagement'
                        """)
                    .bind("id", datasetId)
                    .bind("joiner", joiner)
                    .mapTo(String.class)
                    .list()));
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
      // The wait is in the database, so the test thread does not sleep.
      jdbi.useHandle(handle -> handle.execute("SELECT pg_sleep(0.05)"));
    }
    fail("the conversion never waited on a lock");
  }

  @Test
  void aFailedRowWriteRollsBackTheConversion() {
    publish(datasetId);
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
              RuntimeException.class,
              () -> serviceDAO.convertDacDatasetsToExternal(dacId, userId, CONVERT));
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

    assertEquals(dacId, datasetDAO.findDatasetById(datasetId).getDacId());
    assertNotNull(datasetDAO.findDatasetById(datasetId).getIndexedDate());
    assertEquals(inTheDac(), row(datasetId).orElseThrow());
  }
}
