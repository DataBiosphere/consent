package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.SearchRow;
import org.broadinstitute.consent.http.service.TypedDatasetFilterService;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetProjection;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Synthetic rows for the filter rules of the typed search contract, section 4. */
class TypedDatasetFilterDAOTest extends DAOTestHelper {

  private TypedDatasetFilterDAO dao;
  private Integer userId;
  private final List<Integer> rows = new ArrayList<>();

  @BeforeEach
  void setUp() {
    dao = jdbi.onDemand(TypedDatasetFilterDAO.class);
    userId = createUser().getUserId();
    rows.clear();
  }

  private final class Row {
    private String accessManagement;
    private List<String> dataUse;
    private List<String> modifiers;
    private List<String> dataTypes;
    private Integer documentDacId;
    private Integer participantCount;
    private String soApprovalModel;
    private Boolean instantApproval;

    private Integer publish() {
      Integer datasetId =
          datasetDAO.insertDataset("dataset " + UUID.randomUUID(), userId, null, null, null);
      jdbi.useHandle(
          handle ->
              handle
                  .attach(DatasetSearchDocumentDAO.class)
                  .writeRows(
                      List.of(
                          new SearchRow(
                              datasetId,
                              "{}",
                              accessManagement,
                              dataUse,
                              modifiers,
                              dataTypes,
                              documentDacId,
                              participantCount,
                              soApprovalModel,
                              instantApproval))));
      rows.add(datasetId);
      return datasetId;
    }
  }

  private Row row() {
    return new Row();
  }

  private Integer dataTypes(List<String> dataTypes) {
    Row row = row();
    row.dataTypes = dataTypes;
    return row.publish();
  }

  private Integer participants(Integer count) {
    Row row = row();
    row.participantCount = count;
    return row.publish();
  }

  private Integer dac(String name) {
    return dacDAO.createDac(name, "description", userId);
  }

  private void setDac(Integer datasetId, Integer dacId) {
    executeSql("UPDATE dataset SET dac_id = %s WHERE dataset_id = %d".formatted(dacId, datasetId));
  }

  private List<Integer> matching(DatasetFilters.Builder filters) {
    return matching(rows, filters.build());
  }

  private List<Integer> matching(List<Integer> datasetIds, DatasetFilters filters) {
    return dao.findMatchingDatasetIds(
        TypedDatasetFilterService.query(
            datasetIds, full(datasetIds), DatasetProjection.LIBRARY, filters),
        0,
        10_000);
  }

  private static Map<Integer, DatasetRowClass> full(List<Integer> datasetIds) {
    return datasetIds.stream().collect(Collectors.toMap(id -> id, id -> DatasetRowClass.FULL));
  }

  private static DatasetFilters.Builder filters() {
    return DatasetFilters.builder();
  }

  @Test
  void testNoFilterReturnsEachVisibleDatasetInIdOrder() {
    Integer first = row().publish();
    Integer second = row().publish();
    Integer notVisible = row().publish();
    Integer notPublished = datasetDAO.insertDataset("draft", userId, null, null, null);

    assertEquals(
        List.of(first, second),
        matching(List.of(second, first, notPublished), DatasetFilters.NONE));
    assertEquals(List.of(first, second, notVisible), matching(filters()));
  }

  @Test
  void testListKeyMatchesWhenOneElementIsOneOfTheValues() {
    Integer wgsAndRna = dataTypes(List.of("WGS", "RNA"));
    Integer wes = dataTypes(List.of("WES"));
    dataTypes(null);
    dataTypes(List.of());

    assertEquals(
        List.of(wgsAndRna), matching(filters().values(DatasetSearchKey.DATA_TYPE, List.of("WGS"))));
    assertEquals(
        List.of(wgsAndRna, wes),
        matching(filters().values(DatasetSearchKey.DATA_TYPE, List.of("WES", "RNA"))));
    assertEquals(List.of(), matching(filters().values(DatasetSearchKey.DATA_TYPE, List.of("WG"))));
  }

  @Test
  void testTwoFiltersOnAListKeyMustEachMatchAnElement() {
    Integer wgsAndRna = dataTypes(List.of("WGS", "RNA"));
    dataTypes(List.of("WGS"));

    assertEquals(
        List.of(wgsAndRna),
        matching(
            filters()
                .values(DatasetSearchKey.DATA_TYPE, List.of("WGS"))
                .values(DatasetSearchKey.DATA_TYPE, List.of("RNA"))));
  }

  @Test
  void testListKeysMatchWithoutRegardToCase() {
    Row row = row();
    row.dataUse = List.of("GRU");
    row.modifiers = List.of("NPU", "Pub");
    row.dataTypes = List.of("Whole Genome");
    Integer datasetId = row.publish();

    assertEquals(
        List.of(datasetId), matching(filters().values(DatasetSearchKey.DATA_USE, List.of("gru"))));
    assertEquals(
        List.of(datasetId),
        matching(filters().values(DatasetSearchKey.DATA_USE_MODIFIERS, List.of("PUB"))));
    assertEquals(
        List.of(datasetId),
        matching(filters().values(DatasetSearchKey.DATA_TYPE, List.of("WHOLE GENOME"))));
  }

  @Test
  void testDataUseModifiersMatchTheFullCode() {
    Row row = row();
    row.modifiers = List.of("RS-PD");
    Integer datasetId = row.publish();

    assertEquals(
        List.of(), matching(filters().values(DatasetSearchKey.DATA_USE_MODIFIERS, List.of("RS"))));
    assertEquals(
        List.of(),
        matching(filters().values(DatasetSearchKey.DATA_USE_MODIFIERS, List.of("RS-G"))));
    assertEquals(
        List.of(datasetId),
        matching(filters().values(DatasetSearchKey.DATA_USE_MODIFIERS, List.of("rs-pd"))));
  }

  @Test
  void testDataUseAndModifiersReadTheirOwnColumns() {
    Row row = row();
    row.dataUse = List.of("HMB");
    row.modifiers = List.of("NPU");
    Integer datasetId = row.publish();

    assertEquals(List.of(), matching(filters().values(DatasetSearchKey.DATA_USE, List.of("NPU"))));
    assertEquals(
        List.of(), matching(filters().values(DatasetSearchKey.DATA_USE_MODIFIERS, List.of("HMB"))));
    assertEquals(
        List.of(datasetId),
        matching(
            filters()
                .values(DatasetSearchKey.DATA_USE, List.of("HMB"))
                .values(DatasetSearchKey.DATA_USE_MODIFIERS, List.of("NPU"))));
  }

  @Test
  void testRangeBoundsAreInclusiveAndEachIsOptional() {
    Integer ten = participants(10);
    Integer hundred = participants(100);
    Integer thousand = participants(1000);
    participants(null);
    BigDecimal h = BigDecimal.valueOf(100);

    assertEquals(
        List.of(hundred, thousand),
        matching(filters().range(DatasetSearchKey.PARTICIPANT_COUNT, h, null)));
    assertEquals(
        List.of(ten, hundred),
        matching(filters().range(DatasetSearchKey.PARTICIPANT_COUNT, null, h)));
    assertEquals(
        List.of(hundred), matching(filters().range(DatasetSearchKey.PARTICIPANT_COUNT, h, h)));
    assertEquals(
        List.of(ten, hundred, thousand),
        matching(
            filters()
                .range(
                    DatasetSearchKey.PARTICIPANT_COUNT, BigDecimal.TEN, BigDecimal.valueOf(1000))));
    assertEquals(
        List.of(hundred, thousand),
        matching(
            filters().range(DatasetSearchKey.PARTICIPANT_COUNT, new BigDecimal("99.5"), null)));
    assertEquals(
        List.of(ten),
        matching(
            filters().range(DatasetSearchKey.PARTICIPANT_COUNT, null, new BigDecimal("99.5"))));
  }

  @Test
  void testAccessManagementMatchesWithRegardToCase() {
    Row controlled = row();
    controlled.accessManagement = "controlled";
    Integer datasetId = controlled.publish();
    row().publish();

    assertEquals(
        List.of(datasetId),
        matching(filters().values(DatasetSearchKey.ACCESS_MANAGEMENT, List.of("controlled"))));
    assertEquals(
        List.of(),
        matching(filters().values(DatasetSearchKey.ACCESS_MANAGEMENT, List.of("Controlled"))));
  }

  @Test
  void testSoApprovalModelMatchesWithRegardToCase() {
    Row perRequest = row();
    perRequest.soApprovalModel = "PER_REQUEST";
    Integer datasetId = perRequest.publish();
    Row preAuthorized = row();
    preAuthorized.soApprovalModel = "PRE_AUTHORIZED";
    preAuthorized.publish();
    row().publish();

    assertEquals(
        List.of(datasetId),
        matching(filters().values(DatasetSearchKey.SO_APPROVAL_MODEL, List.of("PER_REQUEST"))));
    assertEquals(
        List.of(),
        matching(filters().values(DatasetSearchKey.SO_APPROVAL_MODEL, List.of("per_request"))));
  }

  @Test
  void testInstantApprovalWithoutAValueMatchesNeitherTrueNorFalse() {
    Row eligible = row();
    eligible.instantApproval = true;
    Integer yes = eligible.publish();
    Row notEligible = row();
    notEligible.instantApproval = false;
    Integer no = notEligible.publish();
    row().publish();

    assertEquals(
        List.of(yes), matching(filters().values(DatasetSearchKey.INSTANT_APPROVAL, List.of(true))));
    assertEquals(
        List.of(no), matching(filters().values(DatasetSearchKey.INSTANT_APPROVAL, List.of(false))));
    assertEquals(
        List.of(yes, no),
        matching(filters().values(DatasetSearchKey.INSTANT_APPROVAL, List.of(true, false))));
  }

  @Test
  void testDacDoesNotMatchADeletedDac() {
    String name = "Deleted DAC " + UUID.randomUUID();
    Integer dacId = dac(name);
    Integer datasetId = row().publish();
    setDac(datasetId, dacId);
    executeSql("UPDATE dac SET deleted = true WHERE dac_id = %d".formatted(dacId));

    assertEquals(List.of(), matching(filters().values(DatasetSearchKey.DAC, List.of(name))));
  }

  @Test
  void testDacFoldsTheCaseOfANonAsciiNameAsPostgresDoes() {
    String name = "Étude ΟΔΟΣ DAC " + UUID.randomUUID();
    Integer dacId = dac(name);
    Integer datasetId = row().publish();
    setDac(datasetId, dacId);

    assertEquals(
        List.of(datasetId),
        matching(filters().values(DatasetSearchKey.DAC, List.of(name.toUpperCase(Locale.ROOT)))));
  }

  @Test
  void testDacMatchesTheCurrentNameOfTheDatasetDacWithoutRegardToCase() {
    String name = "Filter DAC " + UUID.randomUUID();
    Integer dacId = dac(name);
    String otherName = "Other DAC " + UUID.randomUUID();
    Integer other = dac(otherName);
    Row inDac = row();
    inDac.documentDacId = other;
    Integer datasetId = inDac.publish();
    setDac(datasetId, dacId);
    row().publish();

    assertEquals(
        List.of(datasetId),
        matching(filters().values(DatasetSearchKey.DAC, List.of(name.toUpperCase(Locale.ROOT)))));

    String renamed = "Renamed DAC " + UUID.randomUUID();
    executeSql("UPDATE dac SET name = '%s' WHERE dac_id = %d".formatted(renamed, dacId));
    assertEquals(List.of(), matching(filters().values(DatasetSearchKey.DAC, List.of(name))));
    assertEquals(
        List.of(datasetId), matching(filters().values(DatasetSearchKey.DAC, List.of(renamed))));
    assertEquals(List.of(), matching(filters().values(DatasetSearchKey.DAC, List.of(otherName))));
  }

  @Test
  void testEachDacFilterMustNameTheDatasetDac() {
    String name = "Filter DAC " + UUID.randomUUID();
    Integer dacId = dac(name);
    String otherName = "Other DAC " + UUID.randomUUID();
    dac(otherName);
    Integer datasetId = row().publish();
    setDac(datasetId, dacId);
    // A dataset without a DAC matches no DAC filter.
    row().publish();

    assertEquals(
        List.of(datasetId),
        matching(
            filters()
                .values(DatasetSearchKey.DAC, List.of(name, otherName))
                .values(DatasetSearchKey.DAC, List.of(name.toUpperCase()))));
    assertEquals(
        List.of(),
        matching(
            filters()
                .values(DatasetSearchKey.DAC, List.of(name))
                .values(DatasetSearchKey.DAC, List.of(otherName))));
  }

  @Test
  void testFiltersOnDifferentKeysAllApply() {
    Row both = row();
    both.accessManagement = "open";
    both.dataTypes = List.of("WGS");
    Integer datasetId = both.publish();
    Row typeOnly = row();
    typeOnly.accessManagement = "controlled";
    typeOnly.dataTypes = List.of("WGS");
    typeOnly.publish();

    assertEquals(
        List.of(datasetId),
        matching(
            filters()
                .values(DatasetSearchKey.ACCESS_MANAGEMENT, List.of("open"))
                .values(DatasetSearchKey.DATA_TYPE, List.of("WGS"))));
  }

  @Test
  void testTheTotalCountsTheRowsOfEveryPage() {
    for (int i = 0; i < 7; i++) {
      Row row = row();
      row.participantCount = i * 10;
      row.dataTypes = i % 2 == 0 ? List.of("WGS") : List.of("RNA");
      row.accessManagement = i % 3 == 0 ? "open" : "controlled";
      row.publish();
    }
    List<DatasetFilters> requests =
        List.of(
            DatasetFilters.NONE,
            filters().values(DatasetSearchKey.DATA_TYPE, List.of("WGS")).build(),
            filters()
                .range(DatasetSearchKey.PARTICIPANT_COUNT, BigDecimal.valueOf(20), null)
                .build(),
            filters()
                .values(DatasetSearchKey.ACCESS_MANAGEMENT, List.of("controlled"))
                .values(DatasetSearchKey.DATA_TYPE, List.of("RNA"))
                .build(),
            filters().values(DatasetSearchKey.SO_APPROVAL_MODEL, List.of("PER_REQUEST")).build());

    for (DatasetFilters request : requests) {
      TypedDatasetFilterQuery query =
          TypedDatasetFilterService.query(rows, full(rows), DatasetProjection.LIBRARY, request);
      List<Integer> all = dao.findMatchingDatasetIds(query, 0, 10_000);
      List<Integer> paged = new ArrayList<>();
      for (int offset = 0; offset < all.size() + 2; offset += 2) {
        paged.addAll(dao.findMatchingDatasetIds(query, offset, 2));
      }

      assertEquals(all.size(), dao.countMatchingDatasets(query));
      assertEquals(all, paged);
    }
  }

  @Test
  void anOffsetPastTheRangeOfAnIntGivesAnEmptyPage() {
    TypedDatasetFilterQuery query =
        TypedDatasetFilterService.query(
            rows, full(rows), DatasetProjection.LIBRARY, DatasetFilters.NONE);

    assertEquals(List.of(), dao.findMatchingDatasetIds(query, Long.MAX_VALUE, 10));
  }

  @Test
  void testPageAndTotalReadTheSameRowsWithTheSameConditions() throws NoSuchMethodException {
    String page =
        sqlOf("findMatchingDatasetIds", TypedDatasetFilterQuery.class, long.class, int.class);
    String total = sqlOf("countMatchingDatasets", TypedDatasetFilterQuery.class);

    assertEquals(fromAndWhere(page), fromAndWhere(total));
  }

  private static String sqlOf(String method, Class<?>... parameterTypes)
      throws NoSuchMethodException {
    return TypedDatasetFilterDAO.class
        .getMethod(method, parameterTypes)
        .getAnnotation(SqlQuery.class)
        .value();
  }

  /** The text from FROM to ORDER BY, or to the end when there is no order. */
  private static String fromAndWhere(String sql) {
    int orderBy = sql.indexOf("ORDER BY");
    return sql.substring(sql.indexOf("FROM"), orderBy < 0 ? sql.length() : orderBy).strip();
  }
}
