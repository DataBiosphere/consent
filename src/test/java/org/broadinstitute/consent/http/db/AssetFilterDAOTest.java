package org.broadinstitute.consent.http.db;

import static org.broadinstitute.consent.http.service.search.AssetFilter.range;
import static org.broadinstitute.consent.http.service.search.AssetFilter.values;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.BIOSPECIMEN_COLLECTION_DATE;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.BIOSPECIMEN_INTERVAL;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.BIOSPECIMEN_INTERVAL_UNIT;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_ACCESS;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_CLOUD;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_DATA_USE;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_DATA_USE_MODIFIERS;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_FORMAT;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_LICENSE;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.PUBLICATION_DATE;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.PUBLICATION_JOURNAL;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.TRIAL_DATES;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.TRIAL_STATUS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.CLINICAL_TRIALS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.FUNDING_RESOURCES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.MODELS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PUBLICATIONS;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.broadinstitute.consent.http.db.AssetFilterDAO.AssetRowMatch;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.SearchAssetType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AssetFilterDAOTest extends DAOTestHelper {

  private AssetFilterDAO dao;
  private Integer userId;

  @BeforeEach
  void setUpDao() {
    dao = jdbi.onDemand(AssetFilterDAO.class);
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

  private List<Integer> matching(List<Integer> datasetIds, AssetFilter... filters) {
    return dao.findDatasetIdsWithMatchingAssets(datasetIds, List.of(filters));
  }

  private static final String Q12_MODELS =
      """
      {"models": [
        {"modelId": 45, "license": "MIT", "format": "PyTorch"},
        {"modelId": 46, "license": "Apache-2.0", "format": "ONNX"}
      ]}
      """;

  @Test
  void twoFiltersOfOneTypeCanMatchTwoDifferentAssets() {
    Integer study7 = dataset(7, Q12_MODELS);
    Integer other = dataset(8, "{\"models\": [{\"modelId\": 47, \"license\": \"MIT\"}]}");

    assertEquals(
        List.of(study7),
        matching(
            List.of(study7, other), values(MODEL_LICENSE, "mit"), values(MODEL_FORMAT, "onnx")));
  }

  @Test
  void twoBoundsOnTwoFieldsCanMatchTwoDifferentAssets() {
    Integer study9 =
        dataset(
            9,
            """
            {"clinicalTrials": [
              {"startDate": "2020-03-01", "endDate": "2030-06-30"},
              {"startDate": "2010-01-01", "endDate": "2015-12-31"}
            ]}
            """);
    Integer late =
        dataset(
            10,
            "{\"clinicalTrials\": [{\"startDate\": \"2020-03-01\", \"endDate\": \"2030-06-30\"}]}");

    assertEquals(
        List.of(study9),
        matching(List.of(study9, late), range(TRIAL_DATES, "2019-01-01", "2025-12-31")));
  }

  @Test
  void containsIgnoresCaseAndMatchesPartOfAWord() {
    Integer mit = dataset(1, "{\"models\": [{\"modelId\": 1, \"license\": \" MIT \"}]}");
    Integer apache = dataset(2, "{\"models\": [{\"modelId\": 2, \"license\": \"Apache\"}]}");

    assertEquals(List.of(mit), matching(List.of(mit, apache), values(MODEL_LICENSE, "mi")));
  }

  @Test
  void oneOfHasRegardToCaseAfterATrim() {
    Integer recruiting = dataset(1, "{\"clinicalTrials\": [{\"status\": \" Recruiting\"}]}");
    Integer completed = dataset(2, "{\"clinicalTrials\": [{\"status\": \"Completed\"}]}");
    List<Integer> both = List.of(recruiting, completed);

    assertEquals(List.of(), matching(both, values(TRIAL_STATUS, "recruiting")));
    assertEquals(
        List.of(recruiting, completed),
        matching(both, values(TRIAL_STATUS, "Recruiting", "Completed")));
  }

  @Test
  void aListFieldMatchesOneElementAndOneStoredTextCountsAsAList() {
    Integer list = dataset(1, "{\"models\": [{\"modelId\": 1, \"cloud\": [\"AWS\", \"GCP\"]}]}");
    Integer text = dataset(2, "{\"models\": [{\"modelId\": 2, \"cloud\": \"gcp\"}]}");
    Integer azure = dataset(3, "{\"models\": [{\"modelId\": 3, \"cloud\": [\"Azure\"]}]}");

    assertEquals(
        List.of(list, text), matching(List.of(list, text, azure), values(MODEL_CLOUD, "GCP")));
  }

  @Test
  void dataUseCodesMatchAsAWholeWithRegardToCase() {
    Integer rs =
        dataset(
            1,
            """
            {"models": [{"modelId": 1, "dataUseSummary": {
              "primary": [{"code": "HMB", "description": "x"}],
              "secondary": [{"code": "NPU"}, {"code": "RS-PD"}]}}]}
            """);
    List<Integer> ids = List.of(rs);

    assertEquals(ids, matching(ids, values(MODEL_DATA_USE, "HMB")));
    assertEquals(List.of(), matching(ids, values(MODEL_DATA_USE, "hmb")));
    assertEquals(ids, matching(ids, values(MODEL_DATA_USE_MODIFIERS, "RS-PD")));
    assertEquals(List.of(), matching(ids, values(MODEL_DATA_USE_MODIFIERS, "RS")));
  }

  @Test
  void anAccessValueThatIsNotOneOfTheThreeMatchesNothing() {
    Integer open = dataset(1, "{\"models\": [{\"modelId\": 1, \"accessManagement\": \"open\"}]}");
    Integer other = dataset(2, "{\"models\": [{\"modelId\": 2, \"accessManagement\": \"Open\"}]}");
    List<Integer> both = List.of(open, other);

    assertEquals(List.of(open), matching(both, values(MODEL_ACCESS, "open", "Open")));
  }

  @Test
  void anAccessValueWithSpacesMatchesNothingAsTheRowShowsNoAccess() {
    Integer open = dataset(1, "{\"models\": [{\"modelId\": 1, \"accessManagement\": \"open\"}]}");
    Integer spaced =
        dataset(2, "{\"models\": [{\"modelId\": 2, \"accessManagement\": \" open \"}]}");

    assertEquals(List.of(open), matching(List.of(open, spaced), values(MODEL_ACCESS, "open")));
  }

  @Test
  void aDateThatIsNotValidMatchesNoRangeAndDoesNotFail() {
    Integer valid = dataset(1, "{\"publications\": [{\"publishedDate\": \"2021-05-01\"}]}");
    Integer invalid =
        dataset(
            2,
            """
            {"publications": [
              {"publishedDate": "2021-13-01"}, {"publishedDate": "May 2021"},
              {"publishedDate": "2021-5-1"}, {"publishedDate": 20210501}, {}
            ]}
            """);
    List<Integer> both = List.of(valid, invalid);

    assertEquals(List.of(valid), matching(both, range(PUBLICATION_DATE, "2021-01-01", null)));
    assertEquals(List.of(valid), matching(both, range(PUBLICATION_DATE, null, "2021-12-31")));
    assertEquals(List.of(), matching(both, range(PUBLICATION_DATE, "2021-05-02", null)));
  }

  @Test
  void aDateWithSpacesAroundItIsTrimmedBeforeTheRange() {
    Integer spaced = dataset(1, "{\"publications\": [{\"publishedDate\": \" 2021-05-01 \"}]}");
    List<Integer> ids = List.of(spaced);
    AssetFilter day = range(PUBLICATION_DATE, "2021-05-01", "2021-05-01");

    assertEquals(ids, matching(ids, day));
    assertEquals(List.of("1/pos:0"), rows(ids, PUBLICATIONS, day));
  }

  @Test
  void aSingleValueStoredInAnArrayMatchesNothingAsTheRowReadsNothing() {
    Integer object =
        dataset(
            1,
            "{\"biospecimens\": [{\"biospecimenId\": 1, \"postMortemInterval\": {\"value\": 5}}]}");
    Integer array =
        dataset(
            2,
            "{\"biospecimens\": [{\"biospecimenId\": 2, \"postMortemInterval\": [{\"value\": 5}]}]}");

    assertEquals(
        List.of(object), matching(List.of(object, array), range(BIOSPECIMEN_INTERVAL, "1", null)));
  }

  @Test
  void aBiospecimenWithoutAnIntervalMatchesNoIntervalFilter() {
    Integer zero =
        dataset(
            1,
            """
            {"biospecimens": [{"biospecimenId": 1,
              "postMortemInterval": {"value": 0, "unit": "HOURS"}, "dateOfCollection": "2020-01-01"}]}
            """);
    Integer none = dataset(2, "{\"biospecimens\": [{\"biospecimenId\": 2}]}");
    List<Integer> both = List.of(zero, none);

    assertEquals(List.of(zero), matching(both, range(BIOSPECIMEN_INTERVAL, "0", "12.5")));
    assertEquals(List.of(zero), matching(both, values(BIOSPECIMEN_INTERVAL_UNIT, "HOURS")));
    assertEquals(
        List.of(zero), matching(both, range(BIOSPECIMEN_COLLECTION_DATE, null, "2020-12-31")));
  }

  @Test
  void anEntryWithoutAValidRecordIdIsNotAnAsset() {
    Integer noId = dataset(1, "{\"models\": [{\"format\": \"ONNX\"}]}");
    Integer zeroId = dataset(2, "{\"models\": [{\"modelId\": 0, \"format\": \"ONNX\"}]}");
    Integer textId = dataset(3, "{\"models\": [{\"modelId\": \"4\", \"format\": \"ONNX\"}]}");
    Integer bigId = dataset(4, "{\"models\": [{\"modelId\": 2147483648, \"format\": \"ONNX\"}]}");
    Integer valid =
        dataset(5, "{\"models\": [\"ONNX\", {\"modelId\": 5.0, \"format\": \"ONNX\"}]}");

    assertEquals(
        List.of(valid),
        matching(List.of(noId, zeroId, textId, bigId, valid), values(MODEL_FORMAT, "onnx")));
  }

  @Test
  void aPositionKeyedEntryNeedsNoId() {
    Integer journal =
        dataset(1, "{\"publications\": [{\"journal\": \"Nature Genetics\"}, \"text\"]}");
    Integer noList = dataset(2, "{\"publications\": {\"journal\": \"Nature Genetics\"}}");
    Integer noAssets = dataset(3, "{}");

    assertEquals(
        List.of(journal),
        matching(
            List.of(journal, noList, noAssets), values(PUBLICATION_JOURNAL, "Nature Genetics")));
  }

  @Test
  void noFiltersKeepEachGivenDataset() {
    Integer first = dataset(1, "{}");
    Integer second = dataset(2, "{}");
    dataset(3, "{}");

    assertEquals(List.of(first, second), matching(List.of(second, first)));
  }

  private int studyKey(int studyId) {
    return studies.entrySet().stream()
        .filter(entry -> entry.getValue() == studyId)
        .findFirst()
        .orElseThrow()
        .getKey();
  }

  private List<String> rows(
      List<Integer> datasetIds, SearchAssetType assetType, AssetFilter... filters) {
    return dao.findAssetRows(datasetIds, assetType, List.of(filters)).stream()
        .map(row -> studyKey(row.studyId()) + "/" + row.assetKey())
        .toList();
  }

  @Test
  void aDocumentThatHoldsTheFormerStudyGivesNoRowAndMatchesNoFilter() {
    Integer moved = dataset(1, 2, "{\"models\": [{\"modelId\": 1, \"license\": \"Hidden\"}]}");

    assertEquals(List.of(), rows(List.of(moved), MODELS));
    assertEquals(List.of(), matching(List.of(moved), values(MODEL_LICENSE, "hidden")));
    assertEquals(List.of(moved), matching(List.of(moved)));
  }

  @Test
  void theLowestDocumentThatHoldsTheStudyGivesItsRowsAndMatches() {
    Integer stale = dataset(1, 2, "{\"models\": [{\"modelId\": 1, \"license\": \"Hidden\"}]}");
    Integer current = dataset(1, "{\"models\": [{\"modelId\": 2, \"license\": \"MIT\"}]}");
    List<Integer> ids = List.of(stale, current);

    assertEquals(List.of("1/id:2"), rows(ids, MODELS));
    assertEquals(current, dao.findAssetRows(ids, MODELS, List.of()).getFirst().datasetId());
    assertEquals(ids, matching(ids, values(MODEL_LICENSE, "mit")));
    assertEquals(List.of(), matching(ids, values(MODEL_LICENSE, "hidden")));
  }

  @Test
  void theFilterUsesTheLowestOfTwoCurrentDocuments() {
    Integer lower = dataset(1, "{\"models\": [{\"modelId\": 1, \"license\": \"MIT\"}]}");
    Integer higher = dataset(1, "{\"models\": [{\"modelId\": 2, \"license\": \"Apache-2.0\"}]}");
    List<Integer> ids = List.of(lower, higher);

    assertEquals(ids, matching(ids, values(MODEL_LICENSE, "mit")));
    assertEquals(List.of(), matching(ids, values(MODEL_LICENSE, "apache-2.0")));
  }

  @Test
  void aStudyThatPassesOneOfTwoStudyFiltersGivesNoRow() {
    Integer id =
        dataset(
            1,
            """
            {"models": [{"modelId": 1, "license": "MIT"}],
             "publications": [{"journal": "Nature"}], "funding": [{}]}
            """);
    List<Integer> ids = List.of(id);

    assertEquals(1, rows(ids, FUNDING_RESOURCES, values(MODEL_LICENSE, "mit")).size());
    assertEquals(
        List.of(),
        rows(
            ids,
            FUNDING_RESOURCES,
            values(MODEL_LICENSE, "mit"),
            values(PUBLICATION_JOURNAL, "Cell")));
  }

  @Test
  void rowFiltersOfTheTabMustMatchTheSameAsset() {
    Integer study7 = dataset(7, Q12_MODELS);
    List<Integer> ids = List.of(study7);

    assertEquals(
        List.of(), rows(ids, MODELS, values(MODEL_LICENSE, "mit"), values(MODEL_FORMAT, "onnx")));
    assertEquals(
        List.of("7/id:46"),
        rows(ids, MODELS, values(MODEL_LICENSE, "apache"), values(MODEL_FORMAT, "onnx")));
  }

  @Test
  void aRangeOnTwoFieldsMustMatchOneTrialAsARowFilter() {
    Integer study9 =
        dataset(
            9,
            """
            {"clinicalTrials": [
              {"startDate": "2020-03-01", "endDate": "2030-06-30"},
              {"startDate": "2010-01-01", "endDate": "2015-12-31"},
              {"startDate": "2019-01-01", "endDate": "2025-12-31", "status": "Completed"}
            ]}
            """);
    List<Integer> ids = List.of(study9);

    assertEquals(
        List.of("9/pos:2"),
        rows(ids, CLINICAL_TRIALS, range(TRIAL_DATES, "2019-01-01", "2025-12-31")));
    assertEquals(
        List.of("9/pos:0", "9/pos:2"),
        rows(ids, CLINICAL_TRIALS, range(TRIAL_DATES, "2019-01-01", null)));
  }

  @Test
  void aFilterOfAnotherTypeNarrowsTheStudiesAndNotTheRows() {
    Integer nature =
        dataset(
            1,
            """
            {"publications": [{"journal": "Nature Genetics"}],
             "models": [{"modelId": 10, "format": "ONNX"}, {"modelId": 9}]}
            """);
    Integer cell =
        dataset(
            2,
            """
            {"publications": [{"journal": "Cell"}], "models": [{"modelId": 11}]}
            """);
    List<Integer> ids = List.of(nature, cell);

    assertEquals(
        List.of("1/id:9", "1/id:10"),
        rows(ids, MODELS, values(PUBLICATION_JOURNAL, "Nature Genetics")));
    assertEquals(
        List.of("1/id:10"),
        rows(
            ids,
            MODELS,
            values(PUBLICATION_JOURNAL, "Nature Genetics", "Cell"),
            values(MODEL_FORMAT, "onnx")));
  }

  @Test
  void twoBoundsOfAnotherTypeCanMatchTwoDifferentAssets() {
    Integer study9 =
        dataset(
            9,
            """
            {"clinicalTrials": [
              {"startDate": "2020-03-01", "endDate": "2030-06-30"},
              {"startDate": "2010-01-01", "endDate": "2015-12-31"}
            ],
             "publications": [{"title": "x"}]}
            """);

    assertEquals(
        List.of("9/pos:0"),
        rows(List.of(study9), PUBLICATIONS, range(TRIAL_DATES, "2019-01-01", "2025-12-31")));
  }

  @Test
  void onlyEntriesThatAreRowsAreRowsAndAStudyGivesItsRowsOnce() {
    Integer first =
        dataset(
            3,
            """
            {"models": [{"modelId": 2}, {"format": "ONNX"}, "text", {"modelId": 1}],
             "publications": ["text", {"journal": "Cell"}]}
            """);
    Integer second = dataset(3, "{\"models\": [{\"modelId\": 2}, {\"modelId\": 1}]}");
    Integer noStudyId = datasetDAO.insertDataset("no study id", userId, null, null, null);
    executeSql(
        """
        INSERT INTO dataset_search_document (dataset_id, document)
        VALUES (%d, '{"study": {"assets": {"models": [{"modelId": 5}]}}}')
        """
            .formatted(noStudyId));
    List<Integer> ids = List.of(first, second, noStudyId);

    assertEquals(List.of("3/id:1", "3/id:2"), rows(ids, MODELS));
    assertEquals(List.of("3/pos:1"), rows(ids, PUBLICATIONS));
    AssetRowMatch row = dao.findAssetRows(ids, PUBLICATIONS, List.of()).getFirst();
    assertEquals(new AssetRowMatch(study(3), first, 1, "pos:1"), row);
  }

  private Integer createStudy() {
    return studyDAO.insertStudy(
        "study " + UUID.randomUUID(), "d", "pi", null, List.of(), true, userId, UUID.randomUUID());
  }
}
