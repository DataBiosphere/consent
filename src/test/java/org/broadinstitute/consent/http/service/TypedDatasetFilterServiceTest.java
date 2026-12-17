package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.SearchRow;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetProjection;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.broadinstitute.consent.http.service.search.SearchOperation;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.FacetBucket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class TypedDatasetFilterServiceTest extends DAOTestHelper {

  private TypedDatasetFilterService service;
  private String dacName;
  private Integer userId;
  private Integer dacId;
  private Integer datasetId;

  @BeforeEach
  void setUp() {
    service = new TypedDatasetFilterService(jdbi);
    userId = createUser().getUserId();
    dacName = "DAC " + UUID.randomUUID();
    dacId = dacDAO.createDac(dacName, "description", userId);
    datasetId = publish();
  }

  private Integer publish() {
    Integer id = datasetDAO.insertDataset("dataset " + UUID.randomUUID(), userId, null, null, null);
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dacId, id));
    jdbi.useHandle(
        handle ->
            handle
                .attach(DatasetSearchDocumentDAO.class)
                .writeRows(
                    List.of(
                        new SearchRow(
                            id,
                            """
                            {"dataUse": {"primary": [{"code": "GRU"}], "secondary": [{"code": "NPU"}]},
                             "study": {"dataTypes": ["WGS"]}}
                            """,
                            "open",
                            List.of("GRU"),
                            List.of("NPU"),
                            List.of("WGS"),
                            dacId,
                            100,
                            "PER_REQUEST",
                            true))));
    return id;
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

  private static final List<TypedSearchRequest.Facet> EACH_FACET =
      Stream.of(
              DatasetSearchKey.DAC,
              DatasetSearchKey.DATA_TYPE,
              DatasetSearchKey.ACCESS_MANAGEMENT,
              DatasetSearchKey.DATA_USE_MODIFIERS,
              DatasetSearchKey.DATA_USE)
          .map(key -> new TypedSearchRequest.Facet(key, 10))
          .toList();

  private Map<String, List<FacetBucket>> facets(
      DatasetRowClass rowClass, DatasetProjection projection, DatasetFilters filters) {
    return service.countFacets(
        List.of(datasetId), Map.of(datasetId, rowClass), projection, filters, EACH_FACET);
  }

  private static List<FacetBucket> one(String value) {
    return List.of(new FacetBucket(value, 1));
  }

  @Test
  void testTheFacetKeysAreTheFiveThatTheQueryCounts() {
    assertEquals(
        EACH_FACET.stream().map(TypedSearchRequest.Facet::key).collect(Collectors.toSet()),
        Stream.of(DatasetSearchKey.values())
            .filter(key -> key.operations().contains(SearchOperation.FACET))
            .collect(Collectors.toSet()));
  }

  @ParameterizedTest
  @EnumSource(
      value = DatasetRowClass.class,
      names = {"FULL", "DAC_MEMBER_ONLY", "DATASET_CREATOR_ONLY"})
  void testRowThatReadsEachDatasetKeyIsInEachFacetInTheOrderOfTheRequest(DatasetRowClass rowClass) {
    Map<String, List<FacetBucket>> facets =
        facets(rowClass, DatasetProjection.LIBRARY, DatasetFilters.NONE);

    assertEquals(
        List.of("dac", "dataType", "accessManagement", "dataUseModifiers", "dataUse"),
        List.copyOf(facets.keySet()));
    assertEquals(
        Map.of(
            "accessManagement", one("open"),
            "dataUse", one("GRU"),
            "dataUseModifiers", one("NPU"),
            "dataType", one("WGS"),
            "dac", one(dacName)),
        facets);
  }

  @Test
  void testSubmittedDarRowIsOnlyInTheDataUseAndDacFacetsAndStillInTheTotal() {
    assertEquals(
        Map.of(
            "accessManagement", List.of(),
            "dataUse", one("GRU"),
            "dataUseModifiers", one("NPU"),
            "dataType", List.of(),
            "dac", one(dacName)),
        facets(
            DatasetRowClass.SUBMITTED_DAR_ONLY, DatasetProjection.DATA_USE, DatasetFilters.NONE));
    assertEquals(
        List.of(datasetId), matching(DatasetRowClass.SUBMITTED_DAR_ONLY, DatasetFilters.NONE));
  }

  @Test
  void testEachRowCountsOnlyInTheFacetsThatItsClassReads() {
    Integer limited = publish();

    assertEquals(
        Map.of(
            "accessManagement", one("open"),
            "dataUse", List.of(new FacetBucket("GRU", 2)),
            "dataUseModifiers", List.of(new FacetBucket("NPU", 2)),
            "dataType", one("WGS"),
            "dac", List.of(new FacetBucket(dacName, 2))),
        service.countFacets(
            List.of(datasetId, limited),
            Map.of(datasetId, DatasetRowClass.FULL, limited, DatasetRowClass.SUBMITTED_DAR_ONLY),
            DatasetProjection.DATA_USE,
            DatasetFilters.NONE,
            EACH_FACET));
  }

  @Test
  void testRowTheProjectionCannotReadIsInNoFacet() {
    assertTrue(
        facets(DatasetRowClass.SUBMITTED_DAR_ONLY, DatasetProjection.LIBRARY, DatasetFilters.NONE)
            .values()
            .stream()
            .allMatch(List::isEmpty));
  }

  @Test
  void testFacetsCountOnlyTheRowsThatEachFilterMatchesTheirOwnKeyIncluded() {
    DatasetFilters wgs =
        DatasetFilters.builder().values(DatasetSearchKey.DATA_TYPE, List.of("wgs")).build();
    DatasetFilters rna =
        DatasetFilters.builder().values(DatasetSearchKey.DATA_TYPE, List.of("rna")).build();

    assertEquals(
        one("WGS"), facets(DatasetRowClass.FULL, DatasetProjection.LIBRARY, wgs).get("dataType"));
    assertTrue(
        facets(DatasetRowClass.FULL, DatasetProjection.LIBRARY, rna).values().stream()
            .allMatch(List::isEmpty));
  }

  @Test
  void testNoFacetGivesNoEntry() {
    assertEquals(
        Map.of(),
        service.countFacets(
            List.of(datasetId),
            Map.of(datasetId, DatasetRowClass.FULL),
            DatasetProjection.LIBRARY,
            DatasetFilters.NONE,
            List.of()));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -1})
  void testAFacetSizeBelowOneIsRefused(int size) {
    List<Integer> ids = List.of(datasetId);
    Map<Integer, DatasetRowClass> full = Map.of(datasetId, DatasetRowClass.FULL);
    List<TypedSearchRequest.Facet> facets =
        List.of(new TypedSearchRequest.Facet(DatasetSearchKey.DAC, size));

    assertThrows(
        IllegalArgumentException.class,
        () ->
            service.countFacets(ids, full, DatasetProjection.LIBRARY, DatasetFilters.NONE, facets));
  }

  @Test
  void testAFacetOnAKeyWithoutFacetsOrWithoutARowClassIsRefused() {
    List<Integer> ids = List.of(datasetId);
    Map<Integer, DatasetRowClass> full = Map.of(datasetId, DatasetRowClass.FULL);
    Map<Integer, DatasetRowClass> none = Map.of();
    DatasetProjection library = DatasetProjection.LIBRARY;
    List<TypedSearchRequest.Facet> participants =
        List.of(new TypedSearchRequest.Facet(DatasetSearchKey.PARTICIPANT_COUNT, 10));
    List<TypedSearchRequest.Facet> repeated =
        List.of(
            new TypedSearchRequest.Facet(DatasetSearchKey.DAC, 10),
            new TypedSearchRequest.Facet(DatasetSearchKey.DAC, 5));

    assertThrows(
        IllegalArgumentException.class,
        () -> service.countFacets(ids, full, library, DatasetFilters.NONE, participants));
    assertThrows(
        IllegalArgumentException.class,
        () -> service.countFacets(ids, full, library, DatasetFilters.NONE, repeated));
    assertThrows(
        IllegalArgumentException.class,
        () -> service.countFacets(ids, none, library, DatasetFilters.NONE, EACH_FACET));
  }
}
