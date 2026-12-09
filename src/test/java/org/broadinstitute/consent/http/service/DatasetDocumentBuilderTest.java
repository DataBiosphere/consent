package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import jakarta.ws.rs.core.Response;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.broadinstitute.consent.http.configurations.ElasticSearchConfiguration;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.enumeration.SoApprovalModel;
import org.broadinstitute.consent.http.matching.TranslationUtil;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.elasticsearch.client.RestClient;
import org.jdbi.v3.core.Handle;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class DatasetDocumentBuilderTest extends DAOTestHelper {

  private OntologyService ontologyService;
  private AssetDataUse assetDataUse;
  private User user;
  private Integer dacId;
  private Integer studyId;
  private Integer datasetId;

  /** A study with a model, and a dataset in a DAC with a translated data use. */
  @BeforeEach
  void setUp() {
    TranslationUtil translationUtil = new TranslationUtil(jdbi);
    ontologyService = new OntologyService(jdbi, null, null, translationUtil);
    assetDataUse = new AssetDataUse(translationUtil);
    user = createUser();
    dacId = dacDAO.createDac("dac " + UUID.randomUUID(), "description", user.getUserId());
    studyId =
        studyDAO.insertStudy(
            "study " + UUID.randomUUID(),
            "description",
            "pi",
            null,
            List.of(),
            true,
            user.getUserId(),
            UUID.randomUUID());
    studyDAO.insertStudyProperty(
        studyId, "models", "Json", "[{\"modelId\": 3, \"dataUse\": {\"generalUse\": true}}]");
    datasetId =
        datasetDAO.insertDataset(
            "original name", user.getUserId(), null, "{\"generalUse\": true}", dacId);
    datasetDAO.updateStudyId(datasetId, studyId);
  }

  private List<DatasetTerm> sentByElasticsearch() throws Exception {
    List<DatasetTerm> sent = new ArrayList<>();
    new ElasticSearchService(
        jdbi,
        mock(DatasetServiceDAO.class),
        mock(RestClient.class),
        mock(ElasticSearchConfiguration.class),
        ontologyService,
        assetDataUse) {
      @Override
      public Response indexDatasetTerms(List<DatasetTerm> datasets) {
        sent.addAll(datasets);
        return Response.ok().build();
      }
    }.indexDatasets(List.of(datasetId));
    return sent;
  }

  private void requireSigningOfficialApproval(Handle handle) {
    handle
        .createUpdate(
            """
            INSERT INTO dac_rule_settings (dac_id, rule_id, user_id, activation_date)
            SELECT :dacId, id, :userId, NOW() FROM dac_automation_rules
            WHERE rule = 'REQUIRE_SO_DAR_APPROVAL'
            """)
        .bind("dacId", dacId)
        .bind("userId", user.getUserId())
        .execute();
  }

  @Test
  void buildsTheDocumentThatTheElasticsearchPathSends() throws Exception {
    jdbi.useHandle(this::requireSigningOfficialApproval);
    List<DatasetTerm> sent = sentByElasticsearch();

    List<DatasetTerm> built =
        jdbi.withHandle(h -> DatasetDocumentBuilder.buildDocuments(h, List.of(datasetId)));

    assertEquals(1, built.size());
    assertNotNull(built.get(0).getDataUse());
    assertNotNull(built.get(0).getStudy().getAssets());
    assertEquals(SoApprovalModel.PER_REQUEST, built.get(0).getSoApprovalModel());
    assertEquals(GsonUtil.getInstance().toJson(sent), GsonUtil.getInstance().toJson(built));
  }

  @Test
  void readsTheUncommittedChangesOfTheHandle() {
    jdbi.useTransaction(
        handle -> {
          handle
              .createUpdate("UPDATE dataset SET name = 'changed name' WHERE dataset_id = :id")
              .bind("id", datasetId)
              .execute();
          handle
              .createUpdate("UPDATE study SET name = 'changed study' WHERE study_id = :id")
              .bind("id", studyId)
              .execute();
          handle
              .createUpdate("UPDATE dac SET name = 'changed dac' WHERE dac_id = :id")
              .bind("id", dacId)
              .execute();
          handle
              .createUpdate("UPDATE users SET display_name = 'changed user' WHERE user_id = :id")
              .bind("id", user.getUserId())
              .execute();
          requireSigningOfficialApproval(handle);

          DatasetTerm inTransaction =
              DatasetDocumentBuilder.buildDocuments(handle, List.of(datasetId)).get(0);
          DatasetTerm committed;
          try (Handle other = jdbi.open()) {
            committed = DatasetDocumentBuilder.buildDocuments(other, List.of(datasetId)).get(0);
          }

          assertEquals("changed name", inTransaction.getDatasetName());
          assertEquals("changed study", inTransaction.getStudy().getStudyName());
          assertEquals(SoApprovalModel.PER_REQUEST, inTransaction.getSoApprovalModel());
          assertEquals("changed dac", inTransaction.getDac().dacName());
          assertEquals("changed user", inTransaction.getCreateUserDisplayName());
          assertEquals("original name", committed.getDatasetName());
          assertEquals(SoApprovalModel.PRE_AUTHORIZED, committed.getSoApprovalModel());
          handle.rollback();
        });
  }

  @Test
  void buildsNothingForNoDatasets() {
    assertEquals(
        List.of(), jdbi.withHandle(h -> DatasetDocumentBuilder.buildDocuments(h, List.of())));
  }

  @Test
  void labelsADiseaseRestrictionAndKeepsTheHandleOpen() {
    executeSql(
        """
        INSERT INTO ontology_index (id, version, ontology, label, usable, json_document, create_user_id)
        VALUES ('doid_4', '1', 'DOID', 'test disease', true,
                '{"id": "DOID_4", "label": "test disease"}', %d)
        """
            .formatted(user.getUserId()));
    executeSql(
        "UPDATE dataset SET data_use = '{\"diseaseRestrictions\": [\"DOID_4\"]}' WHERE dataset_id = %d"
            .formatted(datasetId));
    jdbi.useTransaction(
        handle -> {
          DatasetTerm term =
              DatasetDocumentBuilder.buildDocuments(handle, List.of(datasetId)).get(0);

          assertTrue(GsonUtil.getInstance().toJson(term.getDataUse()).contains("test disease"));
          assertEquals(1, handle.createQuery("SELECT 1").mapTo(Integer.class).one());
        });
  }

  @Test
  void skipsANullDiseaseRestriction() {
    executeSql(
        "UPDATE dataset SET data_use = '{\"diseaseRestrictions\": [null]}' WHERE dataset_id = %d"
            .formatted(datasetId));

    assertEquals(
        1,
        jdbi.withHandle(h -> DatasetDocumentBuilder.buildDocuments(h, List.of(datasetId))).size());
  }

  private void indexTerm(String id, String label, String document) {
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    """
                    INSERT INTO ontology_index
                        (id, version, ontology, label, usable, json_document, create_user_id)
                    VALUES (:id, '1', 'DOID', :label, true, CAST(:document AS jsonb), :userId)
                    """)
                .bind("id", id)
                .bind("label", label)
                .bind("document", document)
                .bind("userId", user.getUserId())
                .execute());
  }

  private void restrictToDiseases(String diseaseRestrictionsJson) {
    executeSql(
        "UPDATE dataset SET data_use = '{\"diseaseRestrictions\": %s}' WHERE dataset_id = %d"
            .formatted(diseaseRestrictionsJson, datasetId));
  }

  private String dataUseJson() {
    DatasetTerm term =
        jdbi.withHandle(h -> DatasetDocumentBuilder.buildDocuments(h, List.of(datasetId))).get(0);
    return GsonUtil.getInstance().toJson(term.getDataUse());
  }

  @Test
  void labelsTheOtherDiseasesWhereTheElasticsearchPathDropsANullOne() throws Exception {
    indexTerm("doid_4", "test disease", "{\"id\": \"DOID_4\", \"label\": \"test disease\"}");
    restrictToDiseases("[null, \"DOID_4\"]");
    List<DatasetTerm> sent = sentByElasticsearch();

    assertFalse(GsonUtil.getInstance().toJson(sent.get(0).getDataUse()).contains("test disease"));
    assertTrue(dataUseJson().contains("test disease"));
  }

  @Test
  void labelsTheOtherDiseasesWhereTheElasticsearchPathDropsATermWithoutADocument()
      throws Exception {
    indexTerm("doid_4", "test disease", "{\"id\": \"DOID_4\", \"label\": \"test disease\"}");
    indexTerm("doid_5", "no document", null);
    restrictToDiseases("[\"DOID_4\", \"DOID_5\"]");

    String sent = GsonUtil.getInstance().toJson(sentByElasticsearch().get(0).getDataUse());
    String dataUse = dataUseJson();

    assertFalse(sent.contains("test disease"));

    assertTrue(dataUse.contains("test disease"));
    assertFalse(dataUse.contains("no document"));
  }

  @Test
  void labelsDiseasesInRestrictionOrderOnBothPaths() throws Exception {
    indexTerm("doid_10", "label ten", "{\"id\": \"DOID_10\", \"label\": \"label ten\"}");
    indexTerm("doid_9", "label nine", "{\"id\": \"DOID_9\", \"label\": \"label nine\"}");
    restrictToDiseases("[\"DOID_9\", \"DOID_10\"]");

    String sent = GsonUtil.getInstance().toJson(sentByElasticsearch().get(0).getDataUse());

    assertTrue(sent.contains("label nine, label ten"));
    assertEquals(sent, dataUseJson());
  }

  @Test
  void matchesAStoredIdWithSurroundingWhitespaceOnBothPaths() throws Exception {
    indexTerm(" doid_4 ", "test disease", "{\"id\": \"DOID_4\", \"label\": \"test disease\"}");
    restrictToDiseases("[\"DOID_4\"]");

    String sent = GsonUtil.getInstance().toJson(sentByElasticsearch().get(0).getDataUse());

    assertTrue(sent.contains("test disease"));
    assertEquals(sent, dataUseJson());
  }

  @Test
  void buildsADatasetWithoutAStudy() {
    Integer noStudyId =
        datasetDAO.insertDataset(
            "no study", user.getUserId(), null, "{\"generalUse\": true}", dacId);

    List<DatasetTerm> built =
        jdbi.withHandle(h -> DatasetDocumentBuilder.buildDocuments(h, List.of(noStudyId)));

    assertEquals(1, built.size());
    assertNull(built.get(0).getStudy());
  }

  @Test
  void skipsANullDataCustodianEmail() {
    studyDAO.insertStudyProperty(
        studyId, "dataCustodianEmail", "json", "[\"custodian@example.com\", null]");

    List<DatasetTerm> built =
        jdbi.withHandle(h -> DatasetDocumentBuilder.buildDocuments(h, List.of(datasetId)));

    assertEquals(List.of("custodian@example.com"), built.get(0).getStudy().getDataCustodianEmail());
  }

  @Test
  void readsAPlainStringDataCustodianEmailAsOneEmail() {
    studyDAO.insertStudyProperty(studyId, "dataCustodianEmail", "string", "custodian@example.com");

    List<DatasetTerm> built =
        jdbi.withHandle(h -> DatasetDocumentBuilder.buildDocuments(h, List.of(datasetId)));

    assertEquals(List.of("custodian@example.com"), built.get(0).getStudy().getDataCustodianEmail());
  }

  @Test
  void readsAJsonStringDataCustodianEmailAsOneEmail() {
    studyDAO.insertStudyProperty(
        studyId, "dataCustodianEmail", "json", "\"custodian@example.com\"");

    List<DatasetTerm> built =
        jdbi.withHandle(h -> DatasetDocumentBuilder.buildDocuments(h, List.of(datasetId)));

    assertEquals(List.of("custodian@example.com"), built.get(0).getStudy().getDataCustodianEmail());
  }

  @Test
  void readsNoEmailFromAJsonObjectDataCustodianEmail() {
    studyDAO.insertStudyProperty(
        studyId, "dataCustodianEmail", "json", "{\"email\": \"custodian@example.com\"}");

    List<DatasetTerm> built =
        jdbi.withHandle(h -> DatasetDocumentBuilder.buildDocuments(h, List.of(datasetId)));

    assertEquals(List.of(), built.get(0).getStudy().getDataCustodianEmail());
  }

  @Test
  void buildsTheStudyTermOncePerStudy() {
    Integer siblingId =
        datasetDAO.insertDataset(
            "sibling", user.getUserId(), null, "{\"generalUse\": true}", dacId);
    datasetDAO.updateStudyId(siblingId, studyId);

    List<DatasetTerm> built =
        jdbi.withHandle(
            h -> DatasetDocumentBuilder.buildDocuments(h, List.of(datasetId, siblingId)));

    assertEquals(2, built.size());
    assertSame(built.get(0).getStudy(), built.get(1).getStudy());
  }

  @Test
  void letsAFailedOntologyLookupEndTheTransaction() {
    executeSql(
        "UPDATE dataset SET data_use = '{\"diseaseRestrictions\": [\"DOID_4\"]}' WHERE dataset_id = %d"
            .formatted(datasetId));
    jdbi.useTransaction(
        handle -> {
          handle.execute("ALTER TABLE ontology_index RENAME TO ontology_index_moved");
          List<Integer> ids = List.of(datasetId);
          assertThrows(
              UnableToExecuteStatementException.class,
              () -> DatasetDocumentBuilder.buildDocuments(handle, ids));
          handle.rollback();
        });
  }

  @Test
  void letsAFailedReadEndTheTransaction() {
    jdbi.useTransaction(
        handle -> {
          handle.execute("ALTER TABLE dac_rule_settings RENAME TO dac_rule_settings_moved");
          List<Integer> ids = List.of(datasetId);
          UnableToExecuteStatementException failure =
              assertThrows(
                  UnableToExecuteStatementException.class,
                  () -> DatasetDocumentBuilder.buildDocuments(handle, ids));
          assertTrue(failure.getMessage().contains("dac_rule_settings"));
          handle.rollback();
        });
  }
}
