package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.service.search.AssetFilter.values;
import static org.broadinstitute.consent.http.service.search.AssetFilterKey.MODEL_LICENSE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.SearchRow;
import org.broadinstitute.consent.http.db.TypedStudyDAO.StudyRow;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.CountsTotal;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.broadinstitute.consent.http.service.search.StudyProjection;
import org.broadinstitute.consent.http.service.search.StudySortKey;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest.Sort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TypedStudyServiceTest extends DAOTestHelper {

  private TypedStudyService service;
  private Integer userId;
  private final Map<Integer, DatasetRowClass> rowClasses = new HashMap<>();

  @BeforeEach
  void setUp() {
    service = new TypedStudyService(jdbi);
    userId = createUser().getUserId();
    rowClasses.clear();
  }

  private Integer study() {
    return studyDAO.insertStudy(
        "study " + UUID.randomUUID(),
        "description",
        "PI",
        null,
        List.of(),
        true,
        userId,
        UUID.randomUUID());
  }

  private Integer dataset(Integer studyId, int participantCount, DatasetRowClass rowClass) {
    return dataset(studyId, participantCount, rowClass, "{}");
  }

  private Integer dataset(
      Integer studyId, int participantCount, DatasetRowClass rowClass, String assets) {
    Integer datasetId =
        datasetDAO.insertDataset("dataset " + UUID.randomUUID(), userId, null, null, null);
    executeSql(
        "UPDATE dataset SET study_id = %d WHERE dataset_id = %d".formatted(studyId, datasetId));
    String document = "{\"study\": {\"studyId\": %d, \"assets\": %s}}".formatted(studyId, assets);
    jdbi.useHandle(
        handle ->
            handle
                .attach(DatasetSearchDocumentDAO.class)
                .writeRows(
                    List.of(
                        new SearchRow(
                            datasetId,
                            document,
                            "open",
                            List.of(),
                            List.of(),
                            List.of("WGS"),
                            null,
                            participantCount,
                            null,
                            null))));
    rowClasses.put(datasetId, rowClass);
    return datasetId;
  }

  private List<StudyRow> studyRows(Sort sort) {
    return service.findStudyRows(
        rowClasses.keySet(), rowClasses, DatasetFilters.NONE, List.of(), sort, 0, 25);
  }

  @ParameterizedTest
  @EnumSource(
      value = DatasetRowClass.class,
      names = {"DAC_MEMBER_ONLY", "SUBMITTED_DAR_ONLY", "DATASET_CREATOR_ONLY"})
  void testALimitedRowCountsInNoStudyRow(DatasetRowClass limited) {
    Integer shared = study();
    Integer full = dataset(shared, 10, DatasetRowClass.FULL);
    dataset(shared, 500, limited);
    dataset(study(), 20, limited);

    List<StudyRow> result = studyRows(null);

    assertEquals(1, result.size());
    assertEquals(List.of(full), result.getFirst().datasetIds());
    assertEquals(10, result.getFirst().totalParticipants());
    assertEquals(
        1, service.countStudies(rowClasses.keySet(), rowClasses, DatasetFilters.NONE, List.of()));
  }

  @Test
  void testAnAssetFilterKeepsTheStudiesWithAMatchingAsset() {
    Integer licensed = study();
    Integer mit =
        dataset(
            licensed,
            10,
            DatasetRowClass.FULL,
            "{\"models\": [{\"modelId\": 1, \"license\": \"MIT\"}]}");
    dataset(
        study(),
        20,
        DatasetRowClass.FULL,
        "{\"models\": [{\"modelId\": 2, \"license\": \"Apache-2.0\"}]}");
    List<AssetFilter> filters = List.of(values(MODEL_LICENSE, "MIT"));

    List<StudyRow> result =
        service.findStudyRows(
            rowClasses.keySet(), rowClasses, DatasetFilters.NONE, filters, null, 0, 25);

    assertEquals(List.of(licensed), result.stream().map(StudyRow::studyId).toList());
    assertEquals(List.of(mit), result.getFirst().datasetIds());
    assertEquals(
        1, service.countStudies(rowClasses.keySet(), rowClasses, DatasetFilters.NONE, filters));
  }

  @Test
  void testTheStudiesMatchTheStudiesTotalWhenADocumentIsOutOfDate() {
    Integer moved = study();
    Integer stale = dataset(study(), 500, DatasetRowClass.FULL);
    executeSql("UPDATE dataset SET study_id = %d WHERE dataset_id = %d".formatted(moved, stale));
    dataset(
        moved, 10, DatasetRowClass.FULL, "{\"models\": [{\"modelId\": 1, \"license\": \"MIT\"}]}");
    DatasetFilters filters =
        DatasetFilters.builder()
            .range(DatasetSearchKey.PARTICIPANT_COUNT, BigDecimal.valueOf(400), null)
            .build();
    List<AssetFilter> assetFilters = List.of(values(MODEL_LICENSE, "MIT"));
    TypedCountsService counts = new TypedCountsService(jdbi, new TypedDatasetFilterService(jdbi));

    long studies = service.countStudies(rowClasses.keySet(), rowClasses, filters, assetFilters);

    assertEquals(
        counts
            .countTotals(
                rowClasses.keySet(), rowClasses.keySet(), rowClasses, filters, assetFilters)
            .get(CountsTotal.STUDIES),
        studies);
    assertEquals(
        studies,
        service
            .findStudyRows(rowClasses.keySet(), rowClasses, filters, assetFilters, null, 0, 25)
            .size());
  }

  @Test
  void testTheSortOfTheRequestOrdersTheRows() {
    Integer small = study();
    dataset(small, 10, DatasetRowClass.FULL);
    Integer large = study();
    dataset(large, 90, DatasetRowClass.FULL);

    assertEquals(
        List.of(large, small),
        studyRows(new Sort(StudySortKey.TOTAL_PARTICIPANTS, true)).stream()
            .map(StudyRow::studyId)
            .toList());
    assertEquals(List.of(small, large), studyRows(null).stream().map(StudyRow::studyId).toList());
  }

  @Test
  void testAnOffsetPastTheRangeOfAnIntGivesAnEmptyPage() {
    dataset(study(), 10, DatasetRowClass.FULL);

    assertEquals(
        List.of(),
        service.findStudyRows(
            rowClasses.keySet(),
            rowClasses,
            DatasetFilters.NONE,
            List.of(),
            null,
            Long.MAX_VALUE,
            25));
  }

  @Test
  void testAVisibleRowWithoutAClassIsRefused() {
    List<Integer> ids = List.of(1);
    Map<Integer, DatasetRowClass> none = Map.of();

    assertThrows(
        IllegalArgumentException.class,
        () -> service.countStudies(ids, none, DatasetFilters.NONE, List.of()));
  }

  @Test
  void testANegativePageOrAKeyOfAnotherViewIsRefusedBeforeTheQuery() {
    List<Integer> ids = List.of();
    Map<Integer, DatasetRowClass> none = Map.of();
    DatasetFilters filters = DatasetFilters.NONE;
    Sort datasetKey = new Sort(DatasetSearchKey.DATA_TYPE, false);

    assertThrows(
        IllegalArgumentException.class,
        () -> service.findStudyRows(ids, none, filters, List.of(), null, -1, 25));
    assertThrows(
        IllegalArgumentException.class,
        () -> service.findStudyRows(ids, none, filters, List.of(), null, 0, -5));
    assertThrows(
        IllegalArgumentException.class,
        () -> service.findStudyRows(ids, none, filters, List.of(), datasetKey, 0, 25));
  }

  @Test
  void testAProjectionReturnsItsFieldsWithValuesInItsOrder() {
    StudyRow row =
        new StudyRow(
            7,
            "Heart Study",
            null,
            "Example PI",
            "Human",
            null,
            List.of("WGS"),
            List.of("custodian@example.org"),
            List.of("GRU"),
            List.of(),
            2,
            4200,
            List.of(101, 102),
            1,
            0);

    Map<String, Object> library = TypedStudyService.project(row, StudyProjection.LIBRARY);
    Map<String, Object> submission = TypedStudyService.project(row, StudyProjection.SUBMISSION);
    Map<String, Object> header = TypedStudyService.project(row, StudyProjection.HEADER);

    assertEquals(
        List.of(
            "studyId",
            "studyName",
            "piName",
            "species",
            "dataTypes",
            "dataUseCodes",
            "datasetCount",
            "totalParticipants",
            "datasetIds",
            "modelCount",
            "workspaceCount"),
        List.copyOf(library.keySet()));
    assertEquals(List.of("custodian@example.org"), submission.get("dataCustodianEmail"));
    assertEquals(library.size() + 1, submission.size());
    assertEquals(
        List.of(
            "studyId",
            "studyName",
            "dataTypes",
            "piName",
            "species",
            "dataCustodianEmail",
            "datasetCount",
            "totalParticipants"),
        List.copyOf(header.keySet()));
    assertEquals(4200L, header.get("totalParticipants"));
  }
}
