package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.rules.DACAutomationRuleType;
import org.jdbi.v3.core.mapper.reflect.ConstructorMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@link DatasetPublication#updateRuleFields}: the row update of a DAC rule change. */
class DatasetRuleFieldsTest extends DAOTestHelper {

  public record Row(Integer dacId, String soApprovalModel, Boolean instantApproval) {}

  private User user;
  private Integer dacId;
  private Integer datasetId;

  /** A published dataset with a general research use, in a DAC with no rule enabled. */
  @BeforeEach
  void setUp() {
    user = createUser();
    dacId =
        dacDAO.createDac("dac " + randomAlphabetic(10), "description", "email", user.getUserId());
    datasetId = insertPublished("{\"generalUse\": true}", dacId);
  }

  private Integer insertDataset(String dataUse, Integer datasetDacId) {
    return datasetDAO.insertDataset(
        "dataset " + randomAlphabetic(10), user.getUserId(), null, dataUse, datasetDacId);
  }

  private Integer insertPublished(String dataUse, Integer datasetDacId) {
    Integer id = insertDataset(dataUse, datasetDacId);
    publish(id);
    return id;
  }

  private void publish(Integer id) {
    jdbi.useTransaction(h -> DatasetPublication.publish(h, user.getUserId(), List.of(id)));
  }

  /** Enables or disables the rule for the DAC, as a toggle does before the row update. */
  private void setRule(DACAutomationRuleType type, boolean enabled) {
    Integer ruleId =
        dacAutomationRuleDAO.findAll().stream()
            .filter(rule -> rule.ruleType() == type)
            .findFirst()
            .orElseThrow()
            .id();
    if (enabled) {
      dacAutomationRuleDAO.auditedInsertDACRuleSetting(dacId, ruleId, user.getUserId());
    } else {
      dacAutomationRuleDAO.auditedDeleteDACRuleSetting(dacId, ruleId, user.getUserId());
    }
  }

  private List<Integer> updateRuleFields() {
    return jdbi.inTransaction(h -> DatasetPublication.updateRuleFields(h, dacId));
  }

  private Optional<Row> row(Integer id) {
    return jdbi.withHandle(
        h ->
            h.registerRowMapper(ConstructorMapper.factory(Row.class))
                .createQuery(
                    """
                    SELECT dac_id, so_approval_model, instant_approval
                    FROM dataset_search_document WHERE dataset_id = :id
                    """)
                .bind("id", id)
                .mapTo(Row.class)
                .findOne());
  }

  private String documentField(Integer id, String key) {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    "SELECT document ->> :key FROM dataset_search_document WHERE dataset_id = :id")
                .bind("key", key)
                .bind("id", id)
                .mapTo(String.class)
                .one());
  }

  /** Each column of the row but its update date, as text. */
  private String fullRow(Integer id) {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    """
                    SELECT CAST(to_jsonb(r) - 'update_date' AS text)
                    FROM dataset_search_document r WHERE dataset_id = :id
                    """)
                .bind("id", id)
                .mapTo(String.class)
                .one());
  }

  private String rowUpdateDate(Integer id) {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    "SELECT update_date::text FROM dataset_search_document WHERE dataset_id = :id")
                .bind("id", id)
                .mapTo(String.class)
                .one());
  }

  @Test
  void itSetsTheApprovalModelOfTheSigningOfficialRule() {
    assertEquals(new Row(dacId, "PRE_AUTHORIZED", false), row(datasetId).orElseThrow());

    setRule(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL, true);
    assertEquals(List.of(datasetId), updateRuleFields());
    assertEquals(new Row(dacId, "PER_REQUEST", false), row(datasetId).orElseThrow());

    setRule(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL, false);
    updateRuleFields();
    assertEquals(new Row(dacId, "PRE_AUTHORIZED", false), row(datasetId).orElseThrow());
  }

  @Test
  void itSetsTheInstantApprovalOfAnApprovalRule() {
    setRule(DACAutomationRuleType.GRU_V1, true);
    updateRuleFields();
    assertEquals(new Row(dacId, "PRE_AUTHORIZED", true), row(datasetId).orElseThrow());

    setRule(DACAutomationRuleType.GRU_V1, false);
    updateRuleFields();
    assertEquals(new Row(dacId, "PRE_AUTHORIZED", false), row(datasetId).orElseThrow());
  }

  /** It changes only the two rule fields of a row. It does not build the document again. */
  @Test
  void itChangesOnlyTheRuleFieldsOfTheDocument() {
    executeSql(
        "UPDATE dataset_search_document SET document = document || '{\"marker\": \"kept\"}'"
            + " WHERE dataset_id = "
            + datasetId);
    setRule(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL, true);
    setRule(DACAutomationRuleType.GRU_V1, true);

    updateRuleFields();

    assertEquals("kept", documentField(datasetId, "marker"));
    assertEquals("PER_REQUEST", documentField(datasetId, "soApprovalModel"));
    assertEquals("true", documentField(datasetId, "instantApprovalEligible"));
    assertEquals(new Row(dacId, "PER_REQUEST", true), row(datasetId).orElseThrow());
  }

  /** The fill builds a missing row. A build here for each one is the slow path of a large DAC. */
  @Test
  void itCreatesNoRowForAPublishedDatasetThatHasNone() {
    executeSql("DELETE FROM dataset_search_document WHERE dataset_id = " + datasetId);
    setRule(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL, true);

    assertEquals(List.of(), updateRuleFields());

    assertTrue(row(datasetId).isEmpty());
    assertNotNull(datasetDAO.findDatasetById(datasetId).getIndexedDate());
  }

  @Test
  void itWritesNothingForADatasetThatIsNotPublished() {
    Integer unpublished = insertDataset("{\"generalUse\": true}", dacId);
    setRule(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL, true);

    assertEquals(List.of(datasetId), updateRuleFields());

    assertTrue(row(unpublished).isEmpty());
    assertNull(datasetDAO.findDatasetById(unpublished).getIndexedDate());
  }

  /** Such a dataset has no {@code dac_id}, and the builder gives it fixed rule fields. */
  @Test
  void itLeavesTheRowOfADatasetThatNamesTheDacOnlyInAProperty() {
    Integer named = insertDataset("{\"generalUse\": true}", null);
    Integer keyId = datasetDAO.getDictionaryTerms().getFirst().getKeyId();
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    """
                    INSERT INTO dataset_property
                        (dataset_id, property_key, schema_property, property_value, property_type,
                         create_date)
                    VALUES (:datasetId, :keyId, 'dataAccessCommitteeId', :dacId, 'number', now())
                    """)
                .bind("datasetId", named)
                .bind("keyId", keyId)
                .bind("dacId", dacId.toString())
                .execute());
    publish(named);
    String before = rowUpdateDate(named);
    setRule(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL, true);

    assertEquals(List.of(datasetId), updateRuleFields());

    assertEquals(before, rowUpdateDate(named));
    assertEquals(new Row(null, "PRE_AUTHORIZED", false), row(named).orElseThrow());
  }

  @Test
  void itLeavesTheRowsOfAnotherDac() {
    Integer otherDac =
        dacDAO.createDac("dac " + randomAlphabetic(10), "description", "email", user.getUserId());
    Integer other = insertPublished("{\"generalUse\": true}", otherDac);
    String before = fullRow(other);
    String beforeDate = rowUpdateDate(other);
    setRule(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL, true);
    setRule(DACAutomationRuleType.GRU_V1, true);

    updateRuleFields();

    assertEquals(before, fullRow(other));
    assertEquals(beforeDate, rowUpdateDate(other));
    assertEquals(new Row(otherDac, "PRE_AUTHORIZED", false), row(other).orElseThrow());
  }

  /**
   * The two fields come from the code of the document builder. A full refresh after each rule
   * change must thus change nothing: not the columns, and not a key of the document.
   */
  @Test
  void theRuleFieldsEqualThoseOfAFullRefresh() {
    List<Integer> ids =
        List.of(
            datasetId,
            insertPublished("{\"hmbResearch\": true}", dacId),
            insertPublished("{\"generalUse\": true, \"nonProfitUse\": true}", dacId),
            insertPublished("{\"diseaseRestrictions\": [\"DOID_162\"]}", dacId),
            insertPublished("{}", dacId),
            insertPublished(null, dacId),
            insertPublished("not a data use", dacId));
    record Change(DACAutomationRuleType type, boolean enabled) {}
    List<Change> changes =
        List.of(
            new Change(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL, true),
            new Change(DACAutomationRuleType.GRU_V1, true),
            new Change(DACAutomationRuleType.HMB_V1, true),
            new Change(DACAutomationRuleType.GRU_DSV1, true),
            new Change(DACAutomationRuleType.HMB_DSV1, true),
            // Each V1 rule goes off before its DSV1 rule, so each DSV1 rule is on alone.
            new Change(DACAutomationRuleType.GRU_V1, false),
            new Change(DACAutomationRuleType.HMB_V1, false),
            new Change(DACAutomationRuleType.GRU_DSV1, false),
            new Change(DACAutomationRuleType.REQUIRE_SO_DAR_APPROVAL, false),
            new Change(DACAutomationRuleType.HMB_DSV1, false));
    for (Change change : changes) {
      setRule(change.type(), change.enabled());
      assertEquals(ids, updateRuleFields());

      List<String> afterUpdate = ids.stream().map(this::fullRow).toList();
      jdbi.useTransaction(h -> DatasetPublication.refresh(h, ids));
      assertEquals(afterUpdate, ids.stream().map(this::fullRow).toList());
    }
  }
}
