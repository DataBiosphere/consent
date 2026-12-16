package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.SearchRow;
import org.broadinstitute.consent.http.db.TypedStudyDAO.StudyRow;
import org.broadinstitute.consent.http.service.TypedDatasetFilterService;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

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
    return dao.findStudyRows(query(filters), 0, 10_000);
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
      List<StudyRow> all = dao.findStudyRows(query(request), 0, 10_000);
      List<StudyRow> paged = new ArrayList<>();
      for (int offset = 0; offset < all.size() + 2; offset += 2) {
        paged.addAll(dao.findStudyRows(query(request), offset, 2));
      }

      assertEquals(all.size(), dao.countStudies(query(request)));
      assertEquals(all, paged);
    }
  }

  @Test
  void testAnOffsetPastTheRangeOfAnIntGivesAnEmptyPage() {
    dataset(study(), 1);

    assertEquals(List.of(), dao.findStudyRows(query(DatasetFilters.NONE), Long.MAX_VALUE, 10));
  }

  @Test
  void testPageAndTotalReadTheSameMatchingDatasets() throws NoSuchMethodException {
    String page = sqlOf("findStudyRows", TypedDatasetFilterQuery.class, long.class, int.class);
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
