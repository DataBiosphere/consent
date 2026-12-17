package org.broadinstitute.consent.http.db;

import static org.broadinstitute.consent.http.service.search.AssetFilter.values;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_ACCESS;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_CLOUD;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_DATA_USE;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_DATA_USE_MODIFIERS;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_FORMAT;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_LICENSE;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.PUBLICATION_ACCESS;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.PUBLICATION_JOURNAL;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.TRIAL_STATUS;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.WORKSPACE_TOOLS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.MODELS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PUBLICATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.WORKSPACES;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.AssetFilterKey;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.broadinstitute.consent.http.service.search.SearchAssetType;
import org.broadinstitute.consent.http.service.search.SearchKey;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest.Facet;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.FacetBucket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AssetFacetDAOTest extends DAOTestHelper {

  private AssetFacetDAO dao;
  private Integer userId;

  @BeforeEach
  void setUpDao() {
    dao = jdbi.onDemand(AssetFacetDAO.class);
    userId = createUser().getUserId();
  }

  private final Map<Integer, Integer> studies = new HashMap<>();

  /** The study that a test names by a small key. */
  private Integer study(int key) {
    return studies.computeIfAbsent(key, k -> createStudy());
  }

  /**
   * A published dataset in the study of the key, whose document has that study, with the asset
   * lists given as JSON.
   */
  private Integer dataset(int studyKey, String assets) {
    return dataset(studyKey, studyKey, assets);
  }

  /** A dataset whose document holds the study it was in when the document was last written. */
  private Integer dataset(int studyKey, int documentStudyKey, String assets) {
    Integer studyId = study(documentStudyKey);
    Integer datasetId =
        datasetDAO.insertDataset("dataset " + UUID.randomUUID(), userId, null, null, null);
    datasetDAO.updateStudyId(datasetId, study(studyKey));
    jdbi.useHandle(
        h ->
            h.createUpdate(
                    """
                    INSERT INTO dataset_search_document (dataset_id, document)
                    VALUES (:id, jsonb_build_object('study', jsonb_build_object(
                        'studyId', :studyId, 'studyName', 'study', 'assets', CAST(:assets AS jsonb))))
                    """)
                .bind("id", datasetId)
                .bind("studyId", studyId)
                .bind("assets", assets)
                .execute());
    return datasetId;
  }

  private List<FacetBucket> facet(
      List<Integer> datasetIds, SearchAssetType type, Facet facet, AssetFilter... filters) {
    return dao.findAssetFacets(datasetIds, type, List.of(filters), List.of(facet))
        .get(facet.key().key());
  }

  private static Facet facet(SearchKey key) {
    return new Facet(key, 10_000);
  }

  private static FacetBucket bucket(String value, long count) {
    return new FacetBucket(value, count);
  }

  @Test
  void aStudyThatPassesOneOfTwoStudyFiltersGivesNoBucket() {
    Integer id =
        dataset(
            1,
            """
            {"models": [{"modelId": 1, "license": "MIT"}],
             "publications": [{"journal": "Nature"}]}
            """);
    List<Integer> ids = List.of(id);

    assertEquals(
        List.of(bucket("MIT", 1)),
        facet(ids, MODELS, facet(MODEL_LICENSE), values(PUBLICATION_JOURNAL, "Nature")));
    assertEquals(
        List.of(),
        facet(
            ids,
            MODELS,
            facet(MODEL_LICENSE),
            values(PUBLICATION_JOURNAL, "Nature"),
            values(TRIAL_STATUS, "Recruiting")));
  }

  @Test
  void ordersBucketsByCountThenValueInByteOrder() {
    Integer datasetId =
        dataset(
            1,
            """
            {"models": [{"modelId": 1, "format": "apple"}, {"modelId": 2, "format": "Zebra"},
                        {"modelId": 3, "format": "ONNX"}, {"modelId": 4, "format": "ONNX"},
                        {"modelId": 5, "format": "PyTorch"}, {"modelId": 6, "format": "PyTorch"}]}
            """);

    assertEquals(
        List.of(bucket("ONNX", 2), bucket("PyTorch", 2), bucket("Zebra", 1), bucket("apple", 1)),
        facet(List.of(datasetId), MODELS, facet(MODEL_FORMAT)));
    assertEquals(
        List.of(bucket("ONNX", 2), bucket("PyTorch", 2), bucket("Zebra", 1)),
        facet(List.of(datasetId), MODELS, new Facet(MODEL_FORMAT, 3)));
  }

  @Test
  void trimsValuesAndPutsNoBlankOrMissingValueInABucket() {
    Integer datasetId =
        dataset(
            1,
            """
            {"models": [{"modelId": 1, "format": " ONNX "}, {"modelId": 2, "format": "ONNX"},
                        {"modelId": 3, "format": "  "}, {"modelId": 4, "format": null},
                        {"modelId": 5, "format": 5}, {"modelId": 6}, {"modelId": 7, "format": ["ONNX"]}]}
            """);

    assertEquals(
        List.of(bucket("ONNX", 2)), facet(List.of(datasetId), MODELS, facet(MODEL_FORMAT)));
  }

  @Test
  void aRowCountsOnceInEachBucketOfItsListValues() {
    Integer datasetId =
        dataset(
            1,
            """
            {"models": [{"modelId": 1, "cloud": ["GCP", " GCP", "AWS"]}, {"modelId": 2, "cloud": "GCP"},
                        {"modelId": 3, "dataUseSummary": {"primary": [{"code": "HMB"}],
                          "secondary": [{"code": "NPU"}, {"code": "COL"}, {"code": "NPU"}]}},
                        {"modelId": 4, "dataUseSummary": {"primary": [], "secondary": []}}]}
            """);
    List<Integer> ids = List.of(datasetId);

    assertEquals(
        List.of(bucket("GCP", 2), bucket("AWS", 1)), facet(ids, MODELS, facet(MODEL_CLOUD)));
    assertEquals(List.of(bucket("HMB", 1)), facet(ids, MODELS, facet(MODEL_DATA_USE)));
    assertEquals(
        List.of(bucket("COL", 1), bucket("NPU", 1)),
        facet(ids, MODELS, facet(MODEL_DATA_USE_MODIFIERS)));
  }

  @Test
  void anAccessBucketHoldsOnlyAValueThatTheRowShows() {
    Integer datasetId =
        dataset(
            1,
            """
            {"models": [{"modelId": 1, "accessManagement": "open"},
                        {"modelId": 2, "accessManagement": " open "},
                        {"modelId": 3, "accessManagement": "Open"},
                        {"modelId": 4, "accessManagement": "controlled"}]}
            """);

    assertEquals(
        List.of(bucket("controlled", 1), bucket("open", 1)),
        facet(List.of(datasetId), MODELS, facet(MODEL_ACCESS)));
  }

  @Test
  void countsTheRowsOfAStudyOnceAndOnlyEntriesThatAreRows() {
    String assets =
        """
        {"models": [{"modelId": 1, "license": "MIT"}, {"license": "MIT"}, {"modelId": 0, "license": "MIT"}],
         "publications": [{"journal": "Cell"}, "Cell"]}
        """;
    List<Integer> ids = List.of(dataset(1, assets), dataset(1, assets));

    assertEquals(List.of(bucket("MIT", 1)), facet(ids, MODELS, facet(MODEL_LICENSE)));
    assertEquals(List.of(bucket("Cell", 1)), facet(ids, PUBLICATIONS, facet(PUBLICATION_JOURNAL)));
  }

  @Test
  void bucketsTheAssetsOfTheLowestDatasetOfAStudy() {
    Integer lower = dataset(1, "{\"models\": [{\"modelId\": 1, \"license\": \"MIT\"}]}");
    Integer higher =
        dataset(
            1,
            """
            {"models": [{"modelId": 1, "license": "MIT"}, {"modelId": 2, "license": "MIT"}]}
            """);

    assertEquals(
        List.of(bucket("MIT", 1)), facet(List.of(higher, lower), MODELS, facet(MODEL_LICENSE)));
  }

  @Test
  void bucketsNoValueOfADocumentThatHoldsTheFormerStudy() {
    Integer moved = dataset(1, 2, "{\"models\": [{\"modelId\": 1, \"license\": \"Hidden\"}]}");

    assertEquals(List.of(), facet(List.of(moved), MODELS, facet(MODEL_LICENSE)));
  }

  @Test
  void bucketsTheValuesOfTheLowestDocumentThatHoldsTheStudy() {
    Integer stale = dataset(1, 2, "{\"models\": [{\"modelId\": 1, \"license\": \"Hidden\"}]}");
    Integer current = dataset(1, "{\"models\": [{\"modelId\": 1, \"license\": \"MIT\"}]}");

    assertEquals(
        List.of(bucket("MIT", 1)), facet(List.of(stale, current), MODELS, facet(MODEL_LICENSE)));
  }

  @Test
  void bucketsOnlyTheRowsThatPassTheRowFiltersAndTheStudyFilters() {
    Integer cell =
        dataset(
            1,
            """
            {"publications": [{"journal": "Cell", "access": "Open"},
                              {"journal": "Nature", "access": "Restricted"}],
             "clinicalTrials": [{"status": "Recruiting"}]}
            """);
    Integer other =
        dataset(2, "{\"publications\": [{\"journal\": \"Science\", \"access\": \"Open\"}]}");
    List<Integer> ids = List.of(cell, other);

    assertEquals(
        List.of(bucket("Cell", 1), bucket("Nature", 1)),
        facet(ids, PUBLICATIONS, facet(PUBLICATION_JOURNAL), values(TRIAL_STATUS, "Recruiting")));
    assertEquals(
        List.of(bucket("Cell", 1), bucket("Science", 1)),
        facet(ids, PUBLICATIONS, facet(PUBLICATION_JOURNAL), values(PUBLICATION_ACCESS, "Open")));
    assertEquals(
        List.of(bucket("Cell", 1)),
        facet(
            ids,
            PUBLICATIONS,
            facet(PUBLICATION_JOURNAL),
            values(TRIAL_STATUS, "Recruiting"),
            values(PUBLICATION_ACCESS, "Open")));
  }

  @Test
  void givesEachRequestedFacetAnEntryInTheOrderOfTheRequest() {
    Integer datasetId = dataset(1, "{\"workspaces\": [{\"workspaceId\": 1, \"tools\": [\"R\"]}]}");

    Map<String, List<FacetBucket>> facets =
        dao.findAssetFacets(
            List.of(datasetId),
            WORKSPACES,
            List.of(),
            List.of(facet(AssetFilterKey.WORKSPACE_PLATFORM), facet(WORKSPACE_TOOLS)));
    assertEquals(List.of("workspacePlatform", "workspaceTools"), List.copyOf(facets.keySet()));
    assertEquals(List.of(), facets.get("workspacePlatform"));
    assertEquals(List.of(bucket("R", 1)), facets.get("workspaceTools"));
    assertEquals(
        Map.of(), dao.findAssetFacets(List.of(datasetId), WORKSPACES, List.of(), List.of()));
  }

  @Test
  void refusesAKeyThatIsNotAFacetKeyOfTheType() {
    List<Integer> none = List.of();
    for (SearchKey key :
        List.of(
            MODEL_FORMAT,
            AssetFilterKey.WORKSPACE_PLATFORM,
            AssetFilterKey.PUBLICATION_DATE,
            DatasetSearchKey.DAC)) {
      List<Facet> facets = List.of(facet(key));
      assertThrows(
          IllegalArgumentException.class,
          () -> dao.findAssetFacets(none, PUBLICATIONS, List.of(), facets));
    }
  }

  private Integer createStudy() {
    return studyDAO.insertStudy(
        "study " + UUID.randomUUID(), "d", "pi", null, List.of(), true, userId, UUID.randomUUID());
  }
}
