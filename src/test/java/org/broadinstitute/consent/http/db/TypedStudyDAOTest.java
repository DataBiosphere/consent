package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.SearchRow;
import org.broadinstitute.consent.http.db.TypedStudyDAO.StudyRow;
import org.broadinstitute.consent.http.service.TypedDatasetFilterService;
import org.broadinstitute.consent.http.service.dao.DatasetPublication;
import org.broadinstitute.consent.http.service.dao.DatasetServiceDAO;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.broadinstitute.consent.http.service.search.StudySortKey;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

/** Synthetic multi-dataset studies for the study rows of docs/plans/typed-search-studies.md. */
class TypedStudyDAOTest extends DAOTestHelper {

  private TypedStudyDAO dao;
  private Integer userId;
  private final List<Integer> rows = new ArrayList<>();

  @BeforeEach
  void setUp() {
    dao = jdbi.onDemand(TypedStudyDAO.class);
    userId = createUser().getUserId();
    rows.clear();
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

  /** The study term of a document, as the document builder writes it. */
  private static JsonObject term(Integer studyId, String name) {
    JsonObject term = new JsonObject();
    term.addProperty("studyId", studyId);
    if (name != null) {
      term.addProperty("studyName", name);
    }
    return term;
  }

  private final class Row {
    private final Integer studyId;
    private final JsonObject study;
    private Integer participantCount;
    private String accessManagement;
    private List<String> dataUse = List.of();
    private List<String> dataTypes;

    private Row(Integer studyId, JsonObject study) {
      this.studyId = studyId;
      this.study = study;
    }

    private Integer publish() {
      Integer datasetId =
          datasetDAO.insertDataset("dataset " + UUID.randomUUID(), userId, null, null, null);
      if (studyId != null) {
        executeSql(
            "UPDATE dataset SET study_id = %d WHERE dataset_id = %d".formatted(studyId, datasetId));
      }
      JsonObject document = new JsonObject();
      document.addProperty("datasetId", datasetId);
      if (accessManagement != null) {
        document.addProperty("accessManagement", accessManagement);
      }
      JsonArray primary = new JsonArray();
      dataUse.forEach(
          code -> {
            JsonObject entry = new JsonObject();
            entry.addProperty("code", code);
            entry.addProperty("description", "description of " + code);
            primary.add(entry);
          });
      JsonObject summary = new JsonObject();
      summary.add("primary", primary);
      summary.add("secondary", new JsonArray());
      document.add("dataUse", summary);
      if (study != null) {
        document.add("study", study);
      }
      jdbi.useHandle(
          handle ->
              handle
                  .attach(DatasetSearchDocumentDAO.class)
                  .writeRows(
                      List.of(
                          new SearchRow(
                              datasetId,
                              document.toString(),
                              accessManagement,
                              dataUse,
                              null,
                              dataTypes,
                              null,
                              participantCount,
                              null,
                              null))));
      rows.add(datasetId);
      return datasetId;
    }
  }

  private Integer dataset(Integer studyId, Integer participantCount) {
    Row row = new Row(studyId, term(studyId, "name"));
    row.participantCount = participantCount;
    return row.publish();
  }

  private TypedDatasetFilterQuery query(DatasetFilters filters) {
    return TypedDatasetFilterService.query(rows, filters);
  }

  private List<StudyRow> studyRows(DatasetFilters filters) {
    return dao.findStudyRows(query(filters), null, false, 0, 10_000);
  }

  private static JsonArray array(Object... values) {
    JsonArray array = new JsonArray();
    for (Object value : values) {
      if (value instanceof Number number) {
        array.add(number);
      } else if (value instanceof JsonObject object) {
        array.add(object);
      } else {
        array.add((String) value);
      }
    }
    return array;
  }

  private static JsonObject asset(String idField, Object id) {
    JsonObject asset = new JsonObject();
    if (id instanceof Number number) {
      asset.addProperty(idField, number);
    } else {
      asset.addProperty(idField, (String) id);
    }
    return asset;
  }

  @Test
  void testGroupsTheMatchingDatasetsOfEachStudyInStudyIdOrder() {
    Integer first = study();
    Integer second = study();
    Integer a = dataset(second, 100);
    Integer b = dataset(first, 10);
    Integer c = dataset(second, 250);
    Integer d = dataset(first, null);
    dataset(null, 1_000);
    Integer hidden = dataset(first, 5_000);
    rows.remove(hidden);

    List<StudyRow> result = studyRows(DatasetFilters.NONE);

    assertEquals(List.of(first, second), result.stream().map(StudyRow::studyId).toList());
    assertEquals(2, result.get(0).datasetCount());
    assertEquals(10, result.get(0).totalParticipants());
    assertEquals(List.of(b, d), result.get(0).datasetIds());
    assertEquals(2, result.get(1).datasetCount());
    assertEquals(350, result.get(1).totalParticipants());
    assertEquals(List.of(a, c), result.get(1).datasetIds());
    assertEquals(2, dao.countStudies(query(DatasetFilters.NONE)));
  }

  @Test
  void testAFilterNarrowsTheDatasetsOfAStudyAndDropsAStudyWithoutAMatch() {
    Integer mixed = study();
    Integer noMatch = study();
    Row wgs = new Row(mixed, term(mixed, "mixed"));
    wgs.dataTypes = List.of("WGS");
    wgs.participantCount = 40;
    Integer wgsId = wgs.publish();
    Row rna = new Row(mixed, term(mixed, "mixed"));
    rna.dataTypes = List.of("RNA");
    rna.participantCount = 60;
    rna.publish();
    Row other = new Row(noMatch, term(noMatch, "other"));
    other.dataTypes = List.of("RNA");
    other.publish();
    DatasetFilters filters =
        DatasetFilters.builder().values(DatasetSearchKey.DATA_TYPE, List.of("wgs")).build();

    List<StudyRow> result = studyRows(filters);

    assertEquals(1, result.size());
    assertEquals(mixed, result.getFirst().studyId());
    assertEquals(1, result.getFirst().datasetCount());
    assertEquals(40, result.getFirst().totalParticipants());
    assertEquals(List.of(wgsId), result.getFirst().datasetIds());
    assertEquals(1, dao.countStudies(query(filters)));
  }

  @Test
  void testTheStudyFieldsComeFromTheFirstMatchingDocumentAndSkipEmptyValues() {
    Integer studyId = study();
    JsonObject hiddenTerm = term(studyId, "Hidden Study");
    hiddenTerm.addProperty("piName", "Hidden PI");
    Row hidden = new Row(studyId, hiddenTerm);
    hidden.dataTypes = List.of("WGS");
    rows.remove(hidden.publish());
    JsonObject filteredTerm = term(studyId, "Filtered Study");
    filteredTerm.addProperty("piName", "Filtered PI");
    Row filtered = new Row(studyId, filteredTerm);
    filtered.dataTypes = List.of("RNA");
    filtered.publish();
    JsonObject term = term(studyId, "Heart Study");
    term.addProperty("description", "A cohort study.");
    term.addProperty("piName", "");
    term.addProperty("species", "Human");
    term.addProperty("phenotype", 7);
    term.add("dataTypes", array("WGS", "", "RNA-seq", 3));
    term.add("dataCustodianEmail", array("b@example.org", "a@example.org"));
    JsonObject assets = new JsonObject();
    assets.add(
        "models",
        array(
            asset("modelId", 1),
            asset("modelId", 2),
            asset("modelId", 0),
            asset("modelId", 1.5),
            asset("modelId", "3"),
            asset("name", "no id")));
    assets.add("workspaces", array(asset("workspaceId", 2_147_483_647), "not an object"));
    term.add("assets", assets);
    Row first = new Row(studyId, term);
    first.dataTypes = List.of("WGS");
    Integer firstId = first.publish();
    Row later = new Row(studyId, term(studyId, "A later name"));
    later.dataTypes = List.of("WGS");
    Integer laterId = later.publish();

    StudyRow row =
        studyRows(
                DatasetFilters.builder().values(DatasetSearchKey.DATA_TYPE, List.of("wgs")).build())
            .getFirst();

    assertEquals(
        new StudyRow(
            studyId,
            "Heart Study",
            "A cohort study.",
            null,
            "Human",
            null,
            List.of("WGS", "RNA-seq"),
            List.of("b@example.org", "a@example.org"),
            List.of(),
            List.of(),
            2,
            0,
            List.of(firstId, laterId),
            2,
            1),
        row);
  }

  private Integer study(String name, String piName, boolean publicVisibility) {
    return studyDAO.insertStudy(
        name, "description", piName, null, List.of(), publicVisibility, userId, UUID.randomUUID());
  }

  /** A dataset of the study, published with a document that the document builder writes. */
  private Integer publishedDataset(Integer studyId) {
    Integer datasetId =
        datasetDAO.insertDataset("dataset " + UUID.randomUUID(), userId, null, null, null);
    datasetDAO.updateStudyId(datasetId, studyId);
    datasetDAO.updateDatasetIndexedDate(datasetId, true);
    jdbi.useTransaction(handle -> DatasetPublication.refresh(handle, List.of(datasetId)));
    rows.add(datasetId);
    return datasetId;
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void testAMovedDatasetNeverShowsTheFieldsOfItsFormerStudy(boolean searchRowWrites) {
    Integer hidden = study("Hidden Study", "Hidden PI", false);
    Integer visible = study("Visible Study", "Visible PI", true);
    Integer moved = publishedDataset(hidden);
    publishedDataset(visible);

    new DatasetServiceDAO(jdbi, searchRowWrites)
        .convertDatasetToStudy(
            moved,
            visible,
            null,
            () -> {
              datasetDAO.updateStudyId(moved, visible);
              return visible;
            });

    for (StudySortKey key : List.of(StudySortKey.STUDY_NAME, StudySortKey.PI_NAME)) {
      List<StudyRow> result = dao.findStudyRows(query(DatasetFilters.NONE), key, false, 0, 10);
      assertEquals(1, result.size());
      assertEquals(visible, result.getFirst().studyId());
      assertEquals("Visible Study", result.getFirst().studyName());
      assertEquals("Visible PI", result.getFirst().piName());
      assertEquals(2, result.getFirst().datasetCount());
    }
  }

  @Test
  void testAStudyWhoseDocumentsAreAllOfAnotherStudyHasNoStudyFieldsAndSortsLast() {
    Integer named = study();
    new Row(named, term(named, "Named")).publish();
    Integer stale = study();
    JsonObject other = term(named, "Another Study");
    other.addProperty("piName", "Another PI");
    other.add("dataCustodianEmail", array("a@example.org"));
    JsonObject assets = new JsonObject();
    assets.add("models", array(asset("modelId", 1)));
    other.add("assets", assets);
    Row row = new Row(stale, other);
    row.accessManagement = "open";
    row.participantCount = 5;
    Integer staleId = row.publish();

    assertEquals(
        new StudyRow(
            stale,
            null,
            null,
            null,
            null,
            null,
            List.of(),
            List.of(),
            List.of(),
            List.of("open"),
            1,
            5,
            List.of(staleId),
            0,
            0),
        studyRows(DatasetFilters.NONE).getLast());
    assertEquals(List.of(named, stale), order(StudySortKey.STUDY_NAME, false));
    assertEquals(List.of(named, stale), order(StudySortKey.STUDY_NAME, true));
  }

  @Test
  void testAStaleFirstDocumentDoesNotChangeTheSortPosition() {
    Integer apple = study();
    Integer banana = study();
    Integer former = study();
    new Row(apple, term(former, "Former")).publish();
    new Row(apple, term(apple, "Apple")).publish();
    new Row(banana, term(banana, "Banana")).publish();

    assertEquals(List.of(apple, banana), order(StudySortKey.STUDY_NAME, false));
  }

  @Test
  void testTermsSummariesOrderByDatasetCountThenValueAndKeepTen() {
    Integer studyId = study();
    Row hidden = new Row(studyId, term(studyId, "name"));
    hidden.dataUse = List.of("NPU", "z");
    hidden.accessManagement = "external";
    hidden.dataTypes = List.of("WGS");
    rows.remove(hidden.publish());
    Row filtered = new Row(studyId, term(studyId, "name"));
    filtered.dataUse = List.of("NPU", "z");
    filtered.accessManagement = "external";
    filtered.dataTypes = List.of("RNA");
    filtered.publish();
    Row first = new Row(studyId, term(studyId, "name"));
    first.dataUse = List.of("HMB", "HMB", "GRU");
    first.dataTypes = List.of("WGS");
    first.accessManagement = "open";
    first.publish();
    Row second = new Row(studyId, term(studyId, "name"));
    second.dataUse = List.of("GRU", "NPU");
    second.dataTypes = List.of("WGS");
    second.accessManagement = "controlled";
    second.publish();
    Row third = new Row(studyId, term(studyId, "name"));
    third.dataUse = List.of("HMB", "DS", "a", "b", "c", "d", "e", "f", "g", "h");
    third.dataTypes = List.of("WGS");
    third.accessManagement = "controlled";
    third.publish();

    StudyRow row =
        studyRows(
                DatasetFilters.builder().values(DatasetSearchKey.DATA_TYPE, List.of("wgs")).build())
            .getFirst();

    assertEquals(
        List.of("GRU", "HMB", "DS", "NPU", "a", "b", "c", "d", "e", "f"), row.dataUseCodes());
    assertEquals(List.of("controlled", "open"), row.accessTypes());
  }

  @Test
  void testAStudyWithoutParticipantCountsTotalsZero() {
    Integer studyId = study();
    dataset(studyId, null);
    dataset(studyId, null);

    assertEquals(0, studyRows(DatasetFilters.NONE).getFirst().totalParticipants());
  }

  @Test
  void testTheTotalCountsTheRowsOfEveryPage() {
    for (int i = 0; i < 7; i++) {
      Integer studyId = study();
      for (int j = 0; j <= i % 3; j++) {
        Row row = new Row(studyId, term(studyId, "name"));
        row.dataTypes = j % 2 == 0 ? List.of("WGS") : List.of("RNA");
        row.publish();
      }
    }
    List<DatasetFilters> requests =
        List.of(
            DatasetFilters.NONE,
            DatasetFilters.builder().values(DatasetSearchKey.DATA_TYPE, List.of("rna")).build());

    for (DatasetFilters request : requests) {
      List<StudyRow> all = dao.findStudyRows(query(request), null, false, 0, 10_000);
      List<StudyRow> paged = new ArrayList<>();
      for (int offset = 0; offset < all.size() + 2; offset += 2) {
        paged.addAll(dao.findStudyRows(query(request), null, false, offset, 2));
      }

      assertEquals(all.size(), dao.countStudies(query(request)));
      assertEquals(all, paged);
    }
  }

  @Test
  void testAnOffsetPastTheRangeOfAnIntGivesAnEmptyPage() {
    dataset(study(), 1);

    assertEquals(
        List.of(), dao.findStudyRows(query(DatasetFilters.NONE), null, false, Long.MAX_VALUE, 10));
  }

  private List<Integer> order(StudySortKey key, boolean descending) {
    List<StudyRow> all = dao.findStudyRows(query(DatasetFilters.NONE), key, descending, 0, 10_000);
    List<StudyRow> paged = new ArrayList<>();
    for (int offset = 0; offset < all.size(); offset += 2) {
      paged.addAll(dao.findStudyRows(query(DatasetFilters.NONE), key, descending, offset, 2));
    }
    assertEquals(all, paged, key + (descending ? " desc" : " asc"));
    return all.stream().map(StudyRow::studyId).toList();
  }

  private Integer studyWith(String field, JsonElement value) {
    Integer studyId = study();
    JsonObject term = term(studyId, null);
    if (value != null) {
      term.add(field, value);
    }
    new Row(studyId, term).publish();
    return studyId;
  }

  @ParameterizedTest
  @CsvSource({
    "STUDY_NAME, studyName",
    "PHENOTYPE, phenotype",
    "SPECIES, species",
    "PI_NAME, piName"
  })
  void testATextKeySortsByBytesWithTiesByStudyIdAndNoValueLast(StudySortKey key, String field) {
    Integer missing = studyWith(field, null);
    Integer banana = studyWith(field, new JsonPrimitive("banana"));
    Integer zebra = studyWith(field, new JsonPrimitive("Zebra"));
    Integer empty = studyWith(field, new JsonPrimitive(""));
    Integer apple = studyWith(field, new JsonPrimitive("apple"));
    Integer otherBanana = studyWith(field, new JsonPrimitive("banana"));

    assertEquals(List.of(zebra, apple, banana, otherBanana, missing, empty), order(key, false));
    assertEquals(List.of(banana, otherBanana, apple, zebra, missing, empty), order(key, true));
  }

  @Test
  void testCustodianEmailsSortByTheLowestAscendingAndTheHighestDescending() {
    String field = "dataCustodianEmail";
    Integer none = studyWith(field, new JsonArray());
    Integer bz = studyWith(field, array("b@example.org", "z@example.org"));
    Integer ay = studyWith(field, array("y@example.org", "a@example.org"));
    Integer upper = studyWith(field, array("C@example.org"));

    assertEquals(List.of(upper, ay, bz, none), order(StudySortKey.DATA_CUSTODIAN_EMAIL, false));
    assertEquals(List.of(bz, ay, upper, none), order(StudySortKey.DATA_CUSTODIAN_EMAIL, true));
  }

  @Test
  void testMetricKeysSortByTheMatchingDatasetsWithTiesByStudyId() {
    Integer three = study();
    dataset(three, 10);
    dataset(three, 10);
    dataset(three, 10);
    Integer hidden = dataset(three, 1_000);
    rows.remove(hidden);
    Integer one = study();
    dataset(one, 100);
    Integer two = study();
    dataset(two, 30);
    dataset(two, null);
    Integer twoWithoutCounts = study();
    dataset(twoWithoutCounts, null);
    dataset(twoWithoutCounts, null);

    assertEquals(
        List.of(twoWithoutCounts, three, two, one), order(StudySortKey.TOTAL_PARTICIPANTS, false));
    assertEquals(
        List.of(one, three, two, twoWithoutCounts), order(StudySortKey.TOTAL_PARTICIPANTS, true));
    assertEquals(
        List.of(one, two, twoWithoutCounts, three), order(StudySortKey.DATASET_COUNT, false));
    assertEquals(
        List.of(three, two, twoWithoutCounts, one), order(StudySortKey.DATASET_COUNT, true));
    assertEquals(List.of(three, one, two, twoWithoutCounts), order(null, false));
  }

  @Test
  void testAMetricSortCountsOnlyTheDatasetsThatMatchTheFilters() {
    Integer many = study();
    for (int i = 0; i < 3; i++) {
      Row rna = new Row(many, term(many, "many"));
      rna.dataTypes = List.of("RNA");
      rna.publish();
    }
    Row wgs = new Row(many, term(many, "many"));
    wgs.dataTypes = List.of("WGS");
    wgs.publish();
    Integer few = study();
    for (int i = 0; i < 2; i++) {
      Row row = new Row(few, term(few, "few"));
      row.dataTypes = List.of("WGS");
      row.publish();
    }
    DatasetFilters filters =
        DatasetFilters.builder().values(DatasetSearchKey.DATA_TYPE, List.of("wgs")).build();

    assertEquals(
        List.of(few, many),
        dao.findStudyRows(query(filters), StudySortKey.DATASET_COUNT, true, 0, 10).stream()
            .map(StudyRow::studyId)
            .toList());
  }

  @Test
  void testPageAndTotalReadTheSameMatchingDatasets() throws NoSuchMethodException {
    String page =
        sqlOf(
            "findStudyRows",
            TypedDatasetFilterQuery.class,
            StudySortKey.class,
            boolean.class,
            long.class,
            int.class);
    String total = sqlOf("countStudies", TypedDatasetFilterQuery.class);

    assertEquals(matchingCte(page), matchingCte(total));
  }

  private static String sqlOf(String method, Class<?>... parameterTypes)
      throws NoSuchMethodException {
    return TypedStudyDAO.class
        .getMethod(method, parameterTypes)
        .getAnnotation(SqlQuery.class)
        .value();
  }

  /** The text of the {@code matching} CTE, which ends at the first line that closes it. */
  private static String matchingCte(String sql) {
    int start = sql.indexOf("WITH matching AS (");
    return sql.substring(start, sql.indexOf("\n)", start));
  }
}
