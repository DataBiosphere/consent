package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import com.google.gson.JsonParser;
import io.dropwizard.jackson.Jackson;
import jakarta.ws.rs.NotFoundException;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.matching.TranslationUtil;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.models.Study;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.ontology.DataUseSummary;
import org.broadinstitute.consent.http.models.ontology.DataUseTerm;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class StudyAssetServiceTest {

  @Mock private DatasetService datasetService;
  @Mock private TranslationUtil translationUtil;

  private final User user = new User();

  private StudyAssetService service;

  @BeforeEach
  void setUp() {
    service = new StudyAssetService(datasetService, new AssetDataUse(translationUtil));
  }

  /** The shared gate loads the study and passes it through when the user may read it. */
  private void allowVisibility(Study study) {
    when(datasetService.requireReadableStudy(eq(1), any())).thenReturn(study);
  }

  /**
   * Not readable by this caller - either absent, or not publicly visible with the caller neither
   * custodian nor admin. The shared gate answers both the same way, so the assets cannot be used to
   * tell one from the other.
   */
  private void denyVisibility() {
    when(datasetService.requireReadableStudy(eq(1), any()))
        .thenThrow(new NotFoundException("Study not found"));
  }

  /** Assets are read from the promoted first-class property. */
  @Test
  void returnsAssetsOfEachTypeFromPromotedProperties() {
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "publications",
            GsonUtil.getInstance()
                .toJsonTree(List.of(Map.of("publicationId", "pub-1", "title", "A publication"))),
            PropertyType.Json));
    study.addProperty(
        new StudyProperty(
            "models",
            GsonUtil.getInstance().toJsonTree(List.of(Map.of("modelId", "model-1"))),
            PropertyType.Json));
    allowVisibility(study);

    List<Object> publications = service.getAssetsByType(1, user, "publications");

    assertEquals(1, publications.size());
    assertEquals("A publication", ((Map<?, ?>) publications.getFirst()).get("title"));
    assertEquals(1, service.getAssetsByType(1, user, "models").size());
    // A type with no property reads as no assets of that type
    assertEquals(List.of(), service.getAssetsByType(1, user, "workspaces"));
  }

  /**
   * Until every client writes the promoted fields, a study still carrying the legacy assets object
   * must keep reading correctly.
   */
  @Test
  void returnsAssetsOfEachTypeFromLegacyAssetsProperty() {
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "assets",
            GsonUtil.getInstance()
                .toJsonTree(
                    Map.of(
                        "publications",
                        List.of(Map.of("publicationId", "pub-1", "title", "A publication")),
                        "models",
                        List.of(Map.of("modelId", "model-1")))),
            PropertyType.Json));
    allowVisibility(study);

    List<Object> publications = service.getAssetsByType(1, user, "publications");
    List<Object> models = service.getAssetsByType(1, user, "models");

    assertEquals(1, publications.size());
    assertEquals("A publication", ((Map<?, ?>) publications.getFirst()).get("title"));
    assertEquals(1, models.size());
    assertEquals("model-1", ((Map<?, ?>) models.getFirst()).get("modelId"));
    // A key absent from the property reads as no assets of that type
    assertEquals(List.of(), service.getAssetsByType(1, user, "workspaces"));
  }

  /**
   * Each model and workspace that has a data use gets its summary, next to its identifier, as in
   * the index. Jersey writes the list with Jackson, and the index uses Gson, so the test compares
   * the two JSON forms.
   */
  @Test
  void returnsTheDataUseSummaryInTheIndexedShape() throws Exception {
    DataUseSummary summary =
        new DataUseSummary(
            List.of(new DataUseTerm("HMB", "health")), List.of(new DataUseTerm("NPU", "npu")));
    when(translationUtil.translateSummary(any())).thenReturn(summary);
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "models",
            GsonUtil.getInstance()
                .toJsonTree(
                    List.of(
                        Map.of("modelId", 3, "dataUse", Map.of("hmbResearch", true)),
                        Map.of("modelId", 4))),
            PropertyType.Json));
    study.addProperty(
        new StudyProperty(
            "workspaces",
            GsonUtil.getInstance()
                .toJsonTree(List.of(Map.of("workspaceId", "w-1", "dataUse", Map.of()))),
            PropertyType.Json));
    allowVisibility(study);

    List<Object> models = service.getAssetsByType(1, user, "models");
    List<Object> workspaces = service.getAssetsByType(1, user, "workspaces");

    Map<?, ?> model = (Map<?, ?>) models.getFirst();
    assertSame(summary, model.get("dataUseSummary"));
    assertEquals(Map.of("hmbResearch", true), model.get("dataUse"));
    assertEquals("DUOS-M-000003", model.get("duosIdentifier"));
    assertFalse(((Map<?, ?>) models.get(1)).containsKey("dataUseSummary"));
    assertSame(summary, ((Map<?, ?>) workspaces.getFirst()).get("dataUseSummary"));
    assertEquals(
        GsonUtil.getInstance().toJsonTree(models),
        JsonParser.parseString(Jackson.newObjectMapper().writeValueAsString(models)));
  }

  /** Other asset types have no data use, so they pass through as stored. */
  @Test
  void addsNoSummaryToOtherAssetTypes() {
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "publications",
            GsonUtil.getInstance()
                .toJsonTree(List.of(Map.of("title", "A", "dataUse", Map.of("hmbResearch", true)))),
            PropertyType.Json));
    allowVisibility(study);

    List<Object> publications = service.getAssetsByType(1, user, "publications");

    assertFalse(((Map<?, ?>) publications.getFirst()).containsKey("dataUseSummary"));
  }

  @Test
  void testStudyNotFound() {
    denyVisibility();

    assertThrows(NotFoundException.class, () -> service.getAssetsByType(1, user, "publications"));
  }

  /**
   * A study the user may not read must not leak its assets through the sub-resources, the same way
   * StudyResource hides the study itself.
   */
  @Test
  void testStudyNotVisibleToUser() {
    Study study = new Study();
    study.setStudyId(1);
    study.setPublicVisibility(false);
    denyVisibility();

    assertThrows(NotFoundException.class, () -> service.getAssetsByType(1, user, "publications"));
  }

  @Test
  void testStudyWithoutAssetsProperty() {
    Study study = new Study();
    study.setStudyId(1);
    allowVisibility(study);

    assertEquals(List.of(), service.getAssetsByType(1, user, "publications"));
  }

  @Test
  void testNonCollectionAssetValueReadsAsNoAssets() {
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "assets",
            GsonUtil.getInstance().toJsonTree(Map.of("models", "not a list")),
            PropertyType.Json));
    allowVisibility(study);

    assertEquals(List.of(), service.getAssetsByType(1, user, "models"));
  }

  @Test
  void testModelsAreServedWithTheirIdentifierAndNotAStoredOne() {
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(
        new StudyProperty(
            "models",
            GsonUtil.getInstance()
                .toJsonTree(
                    List.of(
                        Map.of("modelId", 45, "duosIdentifier", "DUOS-M-999999"),
                        Map.of("modelId", "client-id", "duosIdentifier", "DUOS-M-000001"))),
            PropertyType.Json));
    allowVisibility(study);

    List<Object> models = service.getAssetsByType(1, user, "models");

    assertEquals("DUOS-M-000045", ((Map<?, ?>) models.get(0)).get("duosIdentifier"));
    assertFalse(((Map<?, ?>) models.get(1)).containsKey("duosIdentifier"));
  }

  /** The assets property is client-managed and unvalidated, so a bad value must not 500. */
  @Test
  void testMalformedAssetsPropertyReadsAsNoAssets() {
    Study study = new Study();
    study.setStudyId(1);
    study.addProperty(new StudyProperty("assets", "not json at all", PropertyType.String));
    allowVisibility(study);

    assertEquals(List.of(), service.getAssetsByType(1, user, "publications"));
  }
}
