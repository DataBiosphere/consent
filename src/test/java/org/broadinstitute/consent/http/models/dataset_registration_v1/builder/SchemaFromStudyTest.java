package org.broadinstitute.consent.http.models.dataset_registration_v1.builder;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.matching.TranslationUtil;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.dataset_registration_v1.DatasetRegistrationSchemaV1;
import org.broadinstitute.consent.http.models.dto.registration.RegistrationRequestMapper;
import org.broadinstitute.consent.http.models.dto.registration.StudyUpdateRequest;
import org.broadinstitute.consent.http.models.dto.registration.StudyUpdateRequestValidator;
import org.broadinstitute.consent.http.models.ontology.DataUseSummary;
import org.broadinstitute.consent.http.models.ontology.DataUseTerm;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.junit.jupiter.api.Test;

class SchemaFromStudyTest {

  private static final List<Object> MODELS =
      List.of(
          Map.of(
              "modelId",
              45L,
              "accessManagement",
              "controlled",
              "dataUse",
              Map.of("hmbResearch", true, "nonProfitUse", true)),
          Map.of("modelId", 46L));
  private static final List<Object> WORKSPACES =
      List.of(Map.of("workspaceId", "w-1", "dataUse", Map.of("hmbResearch", true)));

  private final TranslationUtil translationUtil = mock(TranslationUtil.class);
  private final SchemaFromStudy schemaFromStudy =
      new SchemaFromStudy(new AssetDataUse(translationUtil));

  private static Study studyWithDataUse() {
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty("models", GsonUtil.getInstance().toJsonTree(MODELS), PropertyType.Json));
    study.addProperty(
        new StudyProperty(
            "workspaces", GsonUtil.getInstance().toJsonTree(WORKSPACES), PropertyType.Json));
    return study;
  }

  private DataUseSummary stubSummary() {
    DataUseSummary summary =
        new DataUseSummary(
            List.of(new DataUseTerm("HMB", "health")), List.of(new DataUseTerm("NPU", "npu")));
    when(translationUtil.translateSummary(any())).thenReturn(summary);
    return summary;
  }

  @Test
  void testTheRegistrationCarriesNoStoredIdentifier() {
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "models",
            GsonUtil.getInstance()
                .toJsonTree(List.of(Map.of("modelId", 45, "duosIdentifier", "DUOS-M-000045"))),
            PropertyType.Json));
    study.addProperty(
        new StudyProperty(
            "assets",
            GsonUtil.getInstance()
                .toJsonTree(
                    Map.of(
                        "biospecimens",
                        List.of(Map.of("biospecimenId", 4, "duosIdentifier", "DUOS-B-000004")))),
            PropertyType.Json));

    DatasetRegistrationSchemaV1 schema = schemaFromStudy.build(study);

    assertEquals(List.of(Map.of("modelId", 45L)), schema.getModels());
    assertEquals(List.of(Map.of("biospecimenId", 4L)), schema.getBiospecimens());
    assertEquals(List.of(Map.of("modelId", 45L)), schema.getAssets().get("models"));
    assertEquals(List.of(Map.of("biospecimenId", 4L)), schema.getAssets().get("biospecimens"));
  }

  /**
   * Each model and workspace that has a data use gets its summary, in the top-level lists and in
   * the deprecated assets object, with the raw data use kept.
   */
  @Test
  void testEachEntryWithADataUseHasItsSummary() {
    DataUseSummary summary = stubSummary();

    DatasetRegistrationSchemaV1 schema = schemaFromStudy.build(studyWithDataUse());

    Map<?, ?> model = (Map<?, ?>) schema.getModels().getFirst();
    assertSame(summary, model.get(AssetDataUse.DATA_USE_SUMMARY));
    assertEquals(Map.of("hmbResearch", true, "nonProfitUse", true), model.get("dataUse"));
    assertFalse(((Map<?, ?>) schema.getModels().get(1)).containsKey("dataUseSummary"));
    Map<?, ?> workspace = (Map<?, ?>) schema.getWorkspaces().getFirst();
    assertSame(summary, workspace.get(AssetDataUse.DATA_USE_SUMMARY));
    Map<?, ?> legacyModel = (Map<?, ?>) ((List<?>) schema.getAssets().get("models")).getFirst();
    assertSame(summary, legacyModel.get(AssetDataUse.DATA_USE_SUMMARY));
    Map<?, ?> legacyWorkspace =
        (Map<?, ?>) ((List<?>) schema.getAssets().get("workspaces")).getFirst();
    assertSame(summary, legacyWorkspace.get(AssetDataUse.DATA_USE_SUMMARY));
  }

  /**
   * The top-level lists and the assets object come from one enrichment, so each distinct data use
   * is translated once for the whole response, not once for each place it appears.
   */
  @Test
  void testEachDistinctDataUseIsTranslatedOnce() {
    stubSummary();

    schemaFromStudy.build(studyWithDataUse());

    // The model's data use, then the workspace's.
    verify(translationUtil, times(2)).translateSummary(any());
  }

  /** A study with only the legacy assets object still fills the top-level lists. */
  @Test
  void testTheTopLevelListsReadTheLegacyAssetsObject() {
    stubSummary();
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "assets",
            GsonUtil.getInstance().toJsonTree(Map.of("Models", MODELS, "workspaces", "not a list")),
            PropertyType.Json));

    DatasetRegistrationSchemaV1 schema = schemaFromStudy.build(study);

    assertEquals(2, schema.getModels().size());
    assertTrue(((Map<?, ?>) schema.getModels().getFirst()).containsKey("dataUseSummary"));
    assertEquals(List.of(), schema.getWorkspaces());
    assertEquals("not a list", schema.getAssets().get("workspaces"));
  }

  /** An empty promoted list wins over a stale legacy list, as it does in the assets object. */
  @Test
  void testAnEmptyPromotedListReadsAsNoEntries() {
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "models", GsonUtil.getInstance().toJsonTree(List.of()), PropertyType.Json));
    study.addProperty(
        new StudyProperty(
            "assets",
            GsonUtil.getInstance().toJsonTree(Map.of("models", MODELS)),
            PropertyType.Json));

    DatasetRegistrationSchemaV1 schema = schemaFromStudy.build(study);

    assertEquals(List.of(), schema.getModels());
    assertFalse(schema.getAssets().containsKey("models"));
  }

  /** The registration GET writes the summary in the same shape as the index. */
  @Test
  void testTheSummaryHasTheIndexedShapeInTheRegistrationJson() {
    stubSummary();

    JsonObject json =
        GsonUtil.getRegistrationInstance()
            .toJsonTree(schemaFromStudy.build(studyWithDataUse()))
            .getAsJsonObject();

    JsonObject summary =
        json.getAsJsonArray("models").get(0).getAsJsonObject().getAsJsonObject("dataUseSummary");
    JsonObject expected =
        JsonParser.parseString(
                """
                {"primary": [{"code": "HMB", "description": "health"}],
                 "secondary": [{"code": "NPU", "description": "npu"}]}
                """)
            .getAsJsonObject();
    assertEquals(expected, summary);
  }

  /**
   * A client that saves what the registration GET returned sends the summaries back. The update
   * accepts them, and the study stores only the raw entries.
   */
  @Test
  void testASaveOfTheRegistrationGetStoresNoSummary() throws Exception {
    stubSummary();
    Study study = studyWithDataUse();
    String json = GsonUtil.getRegistrationInstance().toJson(schemaFromStudy.build(study));
    assertTrue(json.contains("dataUseSummary"));

    StudyUpdateRequest request =
        RegistrationRequestMapper.requestObjectMapper().readValue(json, StudyUpdateRequest.class);

    StudyUpdateRequestValidator validator = new StudyUpdateRequestValidator(null);
    assertEquals(List.of(), validator.collectAssetViolations(request, study.getProperties()));
    // With nothing stored, each entry is checked in full, and its summary is still accepted.
    assertEquals(List.of(), validator.collectAssetViolations(request, null));
    List<StudyProperty> stored = new RegistrationRequestMapper().toStudyProperties(request);
    assertEquals(
        GsonUtil.getInstance().toJsonTree(MODELS),
        JsonParser.parseString(findProp(stored, "models").orElseThrow().getValue().toString()));
    assertEquals(
        GsonUtil.getInstance().toJsonTree(WORKSPACES),
        JsonParser.parseString(findProp(stored, "workspaces").orElseThrow().getValue().toString()));
    findProp(stored, "assets")
        .ifPresent(assets -> assertFalse(assets.getValue().toString().contains("dataUseSummary")));
  }

  private static Optional<StudyProperty> findProp(List<StudyProperty> props, String key) {
    return props.stream().filter(p -> p.getKey().equals(key)).findFirst();
  }
}
