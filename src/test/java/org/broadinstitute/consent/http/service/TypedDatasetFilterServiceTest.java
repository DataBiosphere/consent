package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.SearchRow;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetProjection;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class TypedDatasetFilterServiceTest extends DAOTestHelper {

  private TypedDatasetFilterService service;
  private String dacName;
  private Integer datasetId;

  @BeforeEach
  void setUp() {
    service = new TypedDatasetFilterService(jdbi);
    Integer userId = createUser().getUserId();
    dacName = "DAC " + UUID.randomUUID();
    Integer dacId = dacDAO.createDac(dacName, "description", userId);
    datasetId = datasetDAO.insertDataset("dataset " + UUID.randomUUID(), userId, null, null, null);
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dacId, datasetId));
    jdbi.useHandle(
        handle ->
            handle
                .attach(DatasetSearchDocumentDAO.class)
                .writeRows(
                    List.of(
                        new SearchRow(
                            datasetId,
                            "{}",
                            "open",
                            List.of("GRU"),
                            List.of("NPU"),
                            List.of("WGS"),
                            dacId,
                            100,
                            "PER_REQUEST",
                            true))));
  }

  private List<DatasetFilters> filterOnEachKey() {
    return List.of(
        DatasetFilters.builder()
            .values(DatasetSearchKey.ACCESS_MANAGEMENT, List.of("open"))
            .build(),
        DatasetFilters.builder().values(DatasetSearchKey.DATA_USE, List.of("gru")).build(),
        DatasetFilters.builder()
            .values(DatasetSearchKey.DATA_USE_MODIFIERS, List.of("npu"))
            .build(),
        DatasetFilters.builder().values(DatasetSearchKey.DATA_TYPE, List.of("wgs")).build(),
        DatasetFilters.builder().values(DatasetSearchKey.DAC, List.of(dacName)).build(),
        DatasetFilters.builder()
            .range(DatasetSearchKey.PARTICIPANT_COUNT, BigDecimal.ONE, null)
            .build(),
        DatasetFilters.builder()
            .values(DatasetSearchKey.SO_APPROVAL_MODEL, List.of("PER_REQUEST"))
            .build(),
        DatasetFilters.builder().values(DatasetSearchKey.INSTANT_APPROVAL, List.of(true)).build());
  }

  private List<Integer> matching(DatasetRowClass rowClass, DatasetFilters filters) {
    return matching(rowClass, DatasetProjection.DATA_USE, filters);
  }

  private List<Integer> matching(
      DatasetRowClass rowClass, DatasetProjection projection, DatasetFilters filters) {
    Map<Integer, DatasetRowClass> rowClasses = Map.of(datasetId, rowClass);
    List<Integer> page =
        service.findMatchingDatasetIds(List.of(datasetId), rowClasses, projection, filters, 0, 25);
    assertEquals(
        page.size(),
        service.countMatchingDatasets(List.of(datasetId), rowClasses, projection, filters));
    return page;
  }

  @ParameterizedTest
  @EnumSource(
      value = DatasetRowClass.class,
      names = {"FULL", "DAC_MEMBER_ONLY", "DATASET_CREATOR_ONLY"})
  void testRowThatReadsEachDatasetKeyMatchesEachFilter(DatasetRowClass rowClass) {
    for (DatasetFilters filters : filterOnEachKey()) {
      assertEquals(List.of(datasetId), matching(rowClass, filters), filters.keys().toString());
    }
  }

  @Test
  void testSubmittedDarRowMatchesOnlyTheDataUseAndDacFilters() {
    for (DatasetFilters filters : filterOnEachKey()) {
      boolean dataUseFields =
          Set.of(
                  DatasetSearchKey.DATA_USE,
                  DatasetSearchKey.DATA_USE_MODIFIERS,
                  DatasetSearchKey.DAC)
              .containsAll(filters.keys());
      assertEquals(
          dataUseFields ? List.of(datasetId) : List.of(),
          matching(DatasetRowClass.SUBMITTED_DAR_ONLY, filters),
          filters.keys().toString());
    }
    assertEquals(
        List.of(datasetId), matching(DatasetRowClass.SUBMITTED_DAR_ONLY, DatasetFilters.NONE));
  }

  @Test
  void testSubmittedDarRowFailsWhenAnyFilterCannotReadIt() {
    DatasetFilters filters =
        DatasetFilters.builder()
            .values(DatasetSearchKey.DATA_USE, List.of("gru"))
            .values(DatasetSearchKey.DATA_TYPE, List.of("wgs"))
            .build();

    assertEquals(List.of(), matching(DatasetRowClass.SUBMITTED_DAR_ONLY, filters));
    assertEquals(List.of(datasetId), matching(DatasetRowClass.FULL, filters));
  }

  @Test
  void testRowTheProjectionCannotReadIsLeftOutOfThePageAndTotalWithoutFilters() {
    assertEquals(
        List.of(),
        matching(
            DatasetRowClass.SUBMITTED_DAR_ONLY, DatasetProjection.LIBRARY, DatasetFilters.NONE));
    assertEquals(
        List.of(datasetId),
        matching(DatasetRowClass.FULL, DatasetProjection.LIBRARY, DatasetFilters.NONE));
  }

  @Test
  void testAVisibleRowWithoutAClassIsRefused() {
    List<Integer> ids = List.of(datasetId);
    Map<Integer, DatasetRowClass> none = Map.of();
    DatasetProjection library = DatasetProjection.LIBRARY;

    assertThrows(
        IllegalArgumentException.class,
        () -> service.countMatchingDatasets(ids, none, library, DatasetFilters.NONE));
  }

  @Test
  void testANegativeOffsetOrLimitIsRefusedBeforeTheQuery() {
    List<Integer> ids = List.of(datasetId);
    Map<Integer, DatasetRowClass> none = Map.of();
    DatasetProjection library = DatasetProjection.LIBRARY;

    assertThrows(
        IllegalArgumentException.class,
        () -> service.findMatchingDatasetIds(ids, none, library, DatasetFilters.NONE, -1, 25));
    assertThrows(
        IllegalArgumentException.class,
        () -> service.findMatchingDatasetIds(ids, none, library, DatasetFilters.NONE, 0, -5));
  }
}
