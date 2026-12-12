package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import jakarta.ws.rs.NotFoundException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.exceptions.UnprocessableEntityException;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.broadinstitute.consent.http.service.dao.DACAutomationRuleServiceDAO.RuleToggle;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The transaction of a DAC rule toggle (design 4.1b, row 13). */
class DACAutomationRuleServiceDAOTest extends DAOTestHelper {

  private DACAutomationRuleServiceDAO serviceDAO;
  private User user;
  private Integer dacId;
  private Integer datasetId;
  private Integer soRuleId;

  /** A dataset in a DAC with no rule enabled. */
  @BeforeEach
  void setUp() {
    serviceDAO = new DACAutomationRuleServiceDAO(jdbi);
    user = createUser();
    dacId =
        dacDAO.createDac("dac " + randomAlphabetic(10), "description", "email", user.getUserId());
    datasetId = insertDataset(dacId);
    soRuleId = ruleId(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL);
  }

  private Integer insertDataset(Integer datasetDacId) {
    return datasetDAO.insertDataset(
        "dataset " + randomAlphabetic(10),
        user.getUserId(),
        null,
        "{\"generalUse\": true}",
        datasetDacId);
  }

  private static Integer ruleId(DACAutomationRuleType type) {
    return dacAutomationRuleDAO.findAll().stream()
        .filter(rule -> rule.ruleType() == type)
        .findFirst()
        .orElseThrow()
        .id();
  }

  private RuleToggle toggle(Integer ruleId) {
    return serviceDAO.toggleRule(dacId, ruleId, user.getUserId());
  }

  private int count(String table) {
    return jdbi.withHandle(
        h ->
            h.createQuery("SELECT count(*) FROM " + table + " WHERE dac_id = :dacId")
                .bind("dacId", dacId)
                .mapTo(Integer.class)
                .one());
  }

  private boolean enabled(Integer ruleId) {
    return dacAutomationRuleDAO.findAllDACAutomationRulesByDACId(dacId).stream()
        .anyMatch(rule -> rule.id().equals(ruleId) && rule.enabledByUserId() != null);
  }

  @Test
  void enablingARuleReturnsItsStoredActivationDate() {
    RuleToggle result = toggle(soRuleId);

    assertTrue(result.enabled());
    assertNotNull(result.activationDate());
    assertTrue(enabled(soRuleId));
    assertEquals(1, count("dac_rule_audit"));
  }

  @Test
  void disablingARuleRemovesItsSetting() {
    toggle(soRuleId);

    RuleToggle result = toggle(soRuleId);

    assertFalse(result.enabled());
    assertFalse(enabled(soRuleId));
    assertEquals(0, count("dac_rule_settings"));
    assertEquals(2, count("dac_rule_audit"));
  }

  @Test
  void anUnknownRuleFails() {
    assertThrows(UnprocessableEntityException.class, () -> toggle(-1));
  }

  /** The resource finds the DAC before the toggle, and a delete can commit between the two. */
  @Test
  void aToggleOfADeletedDacFails() {
    new DacServiceDAO(jdbi).deleteDacAndRemoveDaaAssociation(user, dacDAO.findById(dacId));

    assertThrows(NotFoundException.class, () -> toggle(soRuleId));

    assertEquals(0, count("dac_rule_settings"));
    assertEquals(0, count("dac_rule_audit"));
  }

  /** The toggle waits on the DAC lock of the delete, and must then see the DAC as deleted. */
  @Test
  void aToggleThatWaitsForADacDeleteFails() {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (Handle delete = jdbi.open()) {
      delete.begin();
      delete.execute("SELECT dac_id FROM dac WHERE dac_id = ? FOR NO KEY UPDATE", dacId);
      delete.execute("UPDATE dac SET deleted = true WHERE dac_id = ?", dacId);
      Future<RuleToggle> toggle = executor.submit(() -> toggle(soRuleId));
      awaitALockWait();
      delete.commit();

      ExecutionException e =
          assertThrows(ExecutionException.class, () -> toggle.get(10, TimeUnit.SECONDS));
      assertInstanceOf(NotFoundException.class, e.getCause());
    } finally {
      executor.shutdownNow();
    }
    assertEquals(0, count("dac_rule_settings"));
  }

  @Test
  void backToBackTogglesEachReadTheLastCommittedRule() {
    for (int toggles = 1; toggles <= 5; toggles++) {
      RuleToggle result = toggle(soRuleId);

      boolean enabled = toggles % 2 == 1;
      assertEquals(enabled, result.enabled());
      assertEquals(enabled, enabled(soRuleId));
    }
  }

  /**
   * Toggles that start together run one after the other on the DAC lock, so each reads the rule
   * that the one before committed. Without that order two of them enable the rule twice.
   */
  @Test
  void concurrentTogglesRunOneAfterTheOther() throws Exception {
    int toggles = 7;
    ExecutorService executor = Executors.newFixedThreadPool(toggles);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<RuleToggle>> results = new ArrayList<>();
      for (int i = 0; i < toggles; i++) {
        results.add(
            executor.submit(
                () -> {
                  start.await();
                  return toggle(soRuleId);
                }));
      }
      start.countDown();
      int enables = 0;
      for (Future<RuleToggle> result : results) {
        enables += result.get(30, TimeUnit.SECONDS).enabled() ? 1 : 0;
      }
      assertEquals(4, enables);
    } finally {
      executor.shutdownNow();
    }

    assertEquals(1, count("dac_rule_settings"));
    assertEquals(toggles, count("dac_rule_audit"));
    assertTrue(enabled(soRuleId));
  }

  /**
   * A dataset write share-locks the DAC, so the toggle must wait for it before it reads. The writer
   * then locks its dataset, as {@code DatasetPublication.lockForWrite} does.
   */
  @Test
  void aToggleWaitsForADatasetWriteOfTheDac() throws Exception {
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (Handle writer = jdbi.open()) {
      writer.begin();
      writer.attach(DatasetSearchDocumentDAO.class).lockDacs(List.of(dacId));
      Future<RuleToggle> toggle = executor.submit(() -> toggle(soRuleId));
      awaitALockWait();

      assertFalse(enabled(soRuleId));
      // The order is the DAC, then the datasets: a toggle that waits for the DAC holds no dataset.
      // Shorter than deadlock_timeout, so a toggle that holds the dataset fails here, not there.
      writer.execute("SET LOCAL lock_timeout = '500ms'");
      assertEquals(
          1, writer.attach(DatasetSearchDocumentDAO.class).lockDatasets(List.of(datasetId)).size());
      writer.commit();
      assertTrue(toggle.get(10, TimeUnit.SECONDS).enabled());
    } finally {
      executor.shutdownNow();
    }
  }

  /**
   * Elasticsearch gets each dataset of the DAC after a toggle, also one that only names it. The
   * property is a number as text: a writer share-locks the DAC that the number names, so a value
   * with a leading zero names the same DAC.
   */
  @Test
  void theDatasetsToIndexAreThoseWithTheDacIdAndThoseThatNameItInAProperty() {
    Integer named = insertDataset(null);
    nameTheDac(named, dacId.toString());
    Integer padded = insertDataset(null);
    nameTheDac(padded, "00" + dacId);
    Integer notANumber = insertDataset(null);
    nameTheDac(notANumber, dacId + "x");
    Integer otherDac =
        dacDAO.createDac("dac " + randomAlphabetic(10), "description", "email", user.getUserId());
    insertDataset(otherDac);

    assertEquals(List.of(datasetId, named, padded), serviceDAO.findDatasetIdsToIndex(dacId));
    assertEquals(
        List.of(dacId),
        jdbi.withHandle(
            h -> h.attach(DatasetSearchDocumentDAO.class).findDacIds(List.of(named, padded))));
  }

  private void nameTheDac(Integer id, String value) {
    Integer keyId = datasetDAO.getDictionaryTerms().getFirst().getKeyId();
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    """
                    INSERT INTO dataset_property
                        (dataset_id, property_key, schema_property, property_value, property_type,
                         create_date)
                    VALUES (:datasetId, :keyId, 'dataAccessCommitteeId', :value, 'number', now())
                    """)
                .bind("datasetId", id)
                .bind("keyId", keyId)
                .bind("value", value)
                .execute());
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
                            AND query LIKE '%FROM dac%FOR NO KEY UPDATE%'
                            AND pid <> pg_backend_pid()
                          """)
                      .mapTo(Integer.class)
                      .one());
      if (waiting > 0) {
        return;
      }
      // The wait is in the database, so the test thread does not sleep.
      jdbi.useHandle(handle -> handle.execute("SELECT pg_sleep(0.05)"));
    }
    fail("the toggle never waited on a lock");
  }
}
