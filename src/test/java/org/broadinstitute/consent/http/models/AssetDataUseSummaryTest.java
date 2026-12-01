package org.broadinstitute.consent.http.models;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.matching.TranslationUtil;
import org.broadinstitute.consent.http.models.ontology.DataUseSummary;
import org.broadinstitute.consent.http.models.ontology.DataUseTerm;
import org.broadinstitute.consent.http.service.ontology.OntologyTerm;
import org.junit.jupiter.api.Test;

/** The read side of {@link AssetDataUse}, against ontology terms in the test database. */
class AssetDataUseSummaryTest extends DAOTestHelper {

  private static final String DISEASE_ID = "DOID_0000001";
  private static final String DISEASE_LABEL = "synthetic test disease";

  private void insertDiseaseTerm() {
    OntologyTerm term = new OntologyTerm(DISEASE_ID, "1", "DOID");
    term.setLabel(DISEASE_LABEL);
    ontologyDAO.batchInsertTerms(List.of(term), createUser().getUserId());
  }

  private static List<String> codes(List<DataUseTerm> terms) {
    return terms.stream().map(DataUseTerm::getCode).toList();
  }

  private static DataUseSummary summaryOf(Object entry) {
    return (DataUseSummary) ((Map<?, ?>) entry).get(AssetDataUse.DATA_USE_SUMMARY);
  }

  @Test
  void testSummaryUsesTheOntologyLabelForDiseaseRestrictions() {
    insertDiseaseTerm();
    AssetDataUse assetDataUse = new AssetDataUse(new TranslationUtil(jdbi));
    List<Object> models =
        List.of(
            Map.of("modelId", 1, "dataUse", Map.of("diseaseRestrictions", List.of(DISEASE_ID))),
            Map.of("modelId", 2, "dataUse", Map.of("hmbResearch", true, "nonProfitUse", true)));

    List<Object> enriched = assetDataUse.withSummaries(StudyAssets.MODELS, models);

    DataUseSummary disease = summaryOf(enriched.get(0));
    assertEquals(List.of("DS"), codes(disease.getPrimary()));
    assertEquals(
        TranslationUtil.DS.formatted(DISEASE_LABEL),
        disease.getPrimary().getFirst().getDescription());
    DataUseSummary hmb = summaryOf(enriched.get(1));
    assertEquals(List.of("HMB"), codes(hmb.getPrimary()));
    assertEquals(List.of("NPU"), codes(hmb.getSecondary()));
    assertEquals(
        Map.of("hmbResearch", true, "nonProfitUse", true),
        ((Map<?, ?>) enriched.get(1)).get(AssetDataUse.DATA_USE),
        "the raw data use stays");
  }

  @Test
  void testStoredSummaryIsReplacedAndOtherKeysKeepTheirOrder() {
    AssetDataUse assetDataUse = new AssetDataUse(new TranslationUtil(jdbi));
    Map<String, Object> entry = new LinkedHashMap<>();
    entry.put("zeta", 1);
    entry.put(AssetDataUse.DATA_USE_SUMMARY, Map.of("primary", List.of("stale")));
    entry.put(AssetDataUse.DATA_USE, Map.of("generalUse", true));
    entry.put("alpha", "kept");

    Map<?, ?> enriched =
        (Map<?, ?>) assetDataUse.withSummaries(StudyAssets.WORKSPACES, List.of(entry)).getFirst();

    assertEquals(
        List.of("zeta", AssetDataUse.DATA_USE, "alpha", AssetDataUse.DATA_USE_SUMMARY),
        List.copyOf(enriched.keySet()));
    assertEquals(List.of("GRU"), codes(summaryOf(enriched).getPrimary()));
    assertEquals(
        Map.of("primary", List.of("stale")),
        entry.get(AssetDataUse.DATA_USE_SUMMARY),
        "the input entry is not changed");
  }

  @Test
  void testEntryWithoutDataUseGetsNoSummary() {
    AssetDataUse assetDataUse = new AssetDataUse(new TranslationUtil(jdbi));
    Map<String, Object> plain = Map.of("modelId", 1, "name", "no data use");
    Map<String, Object> staleOnly =
        Map.of("modelId", 2, AssetDataUse.DATA_USE_SUMMARY, Map.of("primary", List.of()));

    List<Object> enriched =
        assetDataUse.withSummaries(StudyAssets.MODELS, List.of(plain, staleOnly));

    assertSame(plain, enriched.get(0));
    assertEquals(Map.of("modelId", 2), enriched.get(1));
  }

  @Test
  void testMalformedDataUseGetsNoSummary() {
    AssetDataUse assetDataUse = new AssetDataUse(new TranslationUtil(jdbi));
    List<Object> models =
        List.of(
            Map.of("dataUse", Map.of("hmbResearch", "yes")),
            Map.of("dataUse", Map.of("notAField", true)),
            Map.of("dataUse", "not an object", AssetDataUse.DATA_USE_SUMMARY, "stale"));

    List<Object> enriched = assetDataUse.withSummaries(StudyAssets.MODELS, models);

    assertEquals(
        List.of(
            Map.of("dataUse", Map.of("hmbResearch", "yes")),
            Map.of("dataUse", Map.of("notAField", true)),
            Map.of("dataUse", "not an object")),
        enriched);
  }

  @Test
  void testNullDiseaseIdGetsNoSummaryRatherThanOneWithoutTheValidId() {
    insertDiseaseTerm();
    AssetDataUse assetDataUse = new AssetDataUse(new TranslationUtil(jdbi));
    List<Object> diseases = new ArrayList<>();
    diseases.add(DISEASE_ID);
    diseases.add(null);
    Map<String, Object> entry = Map.of("dataUse", Map.of("diseaseRestrictions", diseases));

    List<Object> enriched = assetDataUse.withSummaries(StudyAssets.MODELS, List.of(entry));

    assertSame(entry, enriched.getFirst());
  }

  @Test
  void testAssetsMapEnrichesOnlyModelsAndWorkspaces() {
    AssetDataUse assetDataUse = new AssetDataUse(new TranslationUtil(jdbi));
    List<Object> publications = List.of(Map.of("dataUse", Map.of("generalUse", true)));
    List<Object> models = List.of("not a map", Map.of("dataUse", Map.of("generalUse", true)));
    Map<String, Object> assets = new LinkedHashMap<>();
    assets.put(StudyAssets.PUBLICATIONS, publications);
    assets.put(StudyAssets.MODELS, models);
    assets.put("legacyKey", "legacy value");

    Map<String, Object> enriched = assetDataUse.withSummaries(assets);

    assertEquals(
        List.of(StudyAssets.PUBLICATIONS, StudyAssets.MODELS, "legacyKey"),
        List.copyOf(enriched.keySet()));
    assertSame(publications, enriched.get(StudyAssets.PUBLICATIONS));
    assertEquals("legacy value", enriched.get("legacyKey"));
    List<?> enrichedModels = (List<?>) enriched.get(StudyAssets.MODELS);
    assertEquals("not a map", enrichedModels.get(0));
    assertEquals(List.of("GRU"), codes(summaryOf(enrichedModels.get(1)).getPrimary()));
    assertFalse(
        ((Map<?, ?>) models.get(1)).containsKey(AssetDataUse.DATA_USE_SUMMARY),
        "the input list is not changed");
  }

  @Test
  void testIdenticalDataUseIsTranslatedOnceAcrossAssetTypes() {
    insertDiseaseTerm();
    TranslationUtil translator = spy(new TranslationUtil(jdbi));
    AssetDataUse assetDataUse = new AssetDataUse(translator);
    Map<String, Object> dataUse = Map.of("diseaseRestrictions", List.of(DISEASE_ID));
    Map<String, Object> assets =
        Map.of(
            StudyAssets.MODELS,
            List.of(
                Map.of("modelId", 1, "dataUse", dataUse), Map.of("modelId", 2, "dataUse", dataUse)),
            StudyAssets.WORKSPACES,
            List.of(Map.of("workspaceId", 3, "dataUse", dataUse)));

    Map<String, Object> enriched = assetDataUse.withSummaries(assets);

    verify(translator, times(1)).translateSummary(any());
    DataUseSummary workspaceSummary =
        summaryOf(((List<?>) enriched.get(StudyAssets.WORKSPACES)).getFirst());
    assertEquals(List.of("DS"), codes(workspaceSummary.getPrimary()));
  }

  /**
   * AssetDataUse adds no catch of its own. Note that TranslationUtil already logs and swallows an
   * ontology database error, so for datasets and assets alike that error only drops the DS term.
   */
  @Test
  void testTranslatorExceptionIsNotCaught() {
    TranslationUtil translator = mock(TranslationUtil.class);
    when(translator.translateSummary(any())).thenThrow(new IllegalStateException("ontology down"));
    AssetDataUse assetDataUse = new AssetDataUse(translator);
    List<Object> models = List.of(Map.of("dataUse", Map.of("generalUse", true)));

    assertThrows(
        IllegalStateException.class, () -> assetDataUse.withSummaries(StudyAssets.MODELS, models));
  }

  @Test
  void testNullListAndOtherAssetTypesPassThrough() {
    AssetDataUse assetDataUse = new AssetDataUse(new TranslationUtil(jdbi));
    List<Object> publications = List.of(Map.of("dataUse", Map.of("generalUse", true)));

    assertNull(assetDataUse.withSummaries(StudyAssets.MODELS, null));
    assertSame(publications, assetDataUse.withSummaries(StudyAssets.PUBLICATIONS, publications));
    assertTrue(assetDataUse.withSummaries(StudyAssets.MODELS, List.of()).isEmpty());
  }
}
