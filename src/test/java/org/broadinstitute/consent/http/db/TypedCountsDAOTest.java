package org.broadinstitute.consent.http.db;

import static org.broadinstitute.consent.http.service.search.AssetFilter.range;
import static org.broadinstitute.consent.http.service.search.AssetFilter.values;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_FORMAT;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_LICENSE;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.PUBLICATION_JOURNAL;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.TRIAL_DATES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.BIOSPECIMENS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.CLINICAL_TRIALS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.FUNDING_RESOURCES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.INTELLECTUAL_PROPERTIES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.MODELS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PRESENTATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PUBLICATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.WORKSPACES;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.db.TypedCountsDAO.StudyDatasetCounts;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.SearchAssetType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TypedCountsDAOTest extends DAOTestHelper {

  private TypedCountsDAO dao;
  private Integer userId;

  @BeforeEach
  void setUpDao() {
    dao = jdbi.onDemand(TypedCountsDAO.class);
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

  private Map<SearchAssetType, Long> counts(List<Integer> datasetIds, AssetFilter... filters) {
    return dao.countAssetRows(datasetIds, List.of(filters));
  }

  private static final String EVERY_TYPE =
      """
      {"models": [{"modelId": 1, "license": "MIT", "format": "PyTorch"},
                  {"modelId": 2, "license": "Apache-2.0", "format": "ONNX"}],
       "workspaces": [{"workspaceId": 3}],
       "biospecimens": [{"biospecimenId": 4}, {"biospecimenId": 5}, {"biospecimenId": 6}],
       "clinicalTrials": [{"startDate": "2020-03-01", "endDate": "2030-06-30"},
                          {"startDate": "2010-01-01", "endDate": "2015-12-31"}],
       "publications": [{"journal": "Cell"}],
       "presentations": [{}, {}],
       "intellectualProperties": [{}],
       "funding": [{}, {}, {}, {}]}
      """;

  @Test
  void countsTheRowsOfEachTypeAndAStudyOnceForAllItsDatasets() {
    Integer first = dataset(7, EVERY_TYPE);
    Integer second = dataset(7, EVERY_TYPE);

    assertEquals(
        Map.of(
            MODELS, 2L,
            WORKSPACES, 1L,
            BIOSPECIMENS, 3L,
            CLINICAL_TRIALS, 2L,
            PUBLICATIONS, 1L,
            PRESENTATIONS, 2L,
            INTELLECTUAL_PROPERTIES, 1L,
            FUNDING_RESOURCES, 4L),
        counts(List.of(first, second)));
  }

  @Test
  void countsTheAssetsOfTheLowestDatasetOfAStudy() {
    Integer lower = dataset(7, "{\"models\": [{\"modelId\": 1}]}");
    Integer higher = dataset(7, "{\"models\": [{\"modelId\": 1}, {\"modelId\": 2}]}");

    assertEquals(1L, counts(List.of(higher, lower)).get(MODELS));
  }

  @Test
  void countsNoAssetOfADocumentThatHoldsTheFormerStudy() {
    Integer moved = dataset(1, 2, "{\"models\": [{\"modelId\": 1}]}");

    assertEquals(0L, counts(List.of(moved)).get(MODELS));
  }

  @Test
  void countsTheAssetsOfTheLowestDocumentThatHoldsTheStudy() {
    Integer stale = dataset(1, 2, "{\"models\": [{\"modelId\": 1}, {\"modelId\": 2}]}");
    Integer current = dataset(1, "{\"models\": [{\"modelId\": 1}]}");

    assertEquals(1L, counts(List.of(stale, current)).get(MODELS));
  }

  @Test
  void givesEachTypeAZeroWithoutRows() {
    Map<SearchAssetType, Long> zero =
        Arrays.stream(SearchAssetType.values()).collect(Collectors.toMap(type -> type, type -> 0L));

    assertEquals(zero, counts(List.of(dataset(1, "{}"))));
    assertEquals(zero, counts(List.of()));
  }

  @Test
  void countsOnlyTheEntriesThatAreRows() {
    Integer datasetId =
        dataset(
            1,
            """
            {"models": [{"format": "ONNX"}, {"modelId": 0}, {"modelId": "4"},
                        {"modelId": 2147483648}, "text", {"modelId": 5.0}],
             "workspaces": [{"workspaceId": null}, {"workspaceId": 1.5}],
             "biospecimens": [{}, {"biospecimenId": 9}],
             "publications": ["text", {}, null],
             "funding": {"funderName": "NIH"}}
            """);
    Integer noStudyId = datasetDAO.insertDataset("no study id", userId, null, null, null);
    executeSql(
        """
        INSERT INTO dataset_search_document (dataset_id, document)
        VALUES (%d, '{"study": {"assets": {"models": [{"modelId": 5}]}}}')
        """
            .formatted(noStudyId));

    Map<SearchAssetType, Long> counts = counts(List.of(datasetId, noStudyId));
    assertEquals(1L, counts.get(MODELS));
    assertEquals(0L, counts.get(WORKSPACES));
    assertEquals(1L, counts.get(BIOSPECIMENS));
    assertEquals(1L, counts.get(PUBLICATIONS));
    assertEquals(0L, counts.get(FUNDING_RESOURCES));
  }

  @Test
  void aFilterIsARowFilterOfItsTypeAndAStudyFilterOfTheOthers() {
    Integer mit = dataset(1, EVERY_TYPE);
    Integer apache =
        dataset(
            2,
            """
            {"models": [{"modelId": 7, "license": "Apache-2.0"}],
             "workspaces": [{"workspaceId": 8}, {"workspaceId": 9}]}
            """);

    Map<SearchAssetType, Long> counts = counts(List.of(mit, apache), values(MODEL_LICENSE, "mit"));
    assertEquals(1L, counts.get(MODELS));
    assertEquals(1L, counts.get(WORKSPACES));
    assertEquals(3L, counts.get(BIOSPECIMENS));
    assertEquals(4L, counts.get(FUNDING_RESOURCES));
  }

  @Test
  void rowFiltersMustMatchOneRowAndStudyFiltersCanMatchTwo() {
    Integer study = dataset(1, EVERY_TYPE);
    List<Integer> ids = List.of(study);

    Map<SearchAssetType, Long> counts =
        counts(ids, values(MODEL_LICENSE, "mit"), values(MODEL_FORMAT, "onnx"));
    assertEquals(0L, counts.get(MODELS));
    assertEquals(1L, counts.get(WORKSPACES));

    Map<SearchAssetType, Long> trials = counts(ids, range(TRIAL_DATES, "2019-01-01", "2025-12-31"));
    assertEquals(0L, trials.get(CLINICAL_TRIALS));
    assertEquals(2L, trials.get(MODELS));
  }

  @Test
  void filtersOfTwoOtherTypesMustEachMatchTheStudy() {
    Integer cell = dataset(1, EVERY_TYPE);
    Integer nature =
        dataset(
            2,
            """
            {"models": [{"modelId": 7, "license": "MIT"}],
             "publications": [{"journal": "Nature"}],
             "funding": [{}]}
            """);
    List<Integer> ids = List.of(cell, nature);

    Map<SearchAssetType, Long> counts =
        counts(ids, values(MODEL_LICENSE, "mit"), values(PUBLICATION_JOURNAL, "Cell"));
    assertEquals(4L, counts.get(FUNDING_RESOURCES));
    assertEquals(1L, counts.get(MODELS));
    assertEquals(1L, counts.get(PUBLICATIONS));
  }

  @Test
  void countsDistinctStudiesAndTheDatasetsWithAStudy() {
    Integer studyId = createStudy();
    Integer first = datasetDAO.insertDataset("first", userId, null, null, null);
    Integer second = datasetDAO.insertDataset("second", userId, null, null, null);
    Integer noStudy = datasetDAO.insertDataset("no study", userId, null, null, null);
    datasetDAO.updateStudyId(first, studyId);
    datasetDAO.updateStudyId(second, studyId);

    assertEquals(
        new StudyDatasetCounts(1, 2),
        dao.countStudiesAndDatasets(List.of(first, noStudy), List.of(first, second, noStudy)));
    assertEquals(new StudyDatasetCounts(0, 0), dao.countStudiesAndDatasets(List.of(), List.of()));
  }

  private Integer createStudy() {
    return studyDAO.insertStudy(
        "study " + UUID.randomUUID(), "d", "pi", null, List.of(), true, userId, UUID.randomUUID());
  }
}
