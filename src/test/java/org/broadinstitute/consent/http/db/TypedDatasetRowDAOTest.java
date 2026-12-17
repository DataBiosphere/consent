package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The order and the pages of the datasets view: typed search contract, section 5. */
class TypedDatasetRowDAOTest extends DAOTestHelper {

  private TypedDatasetRowDAO dao;
  private Integer userId;
  private final List<Integer> rows = new ArrayList<>();

  @BeforeEach
  void setUp() {
    dao = jdbi.onDemand(TypedDatasetRowDAO.class);
    userId = createUser().getUserId();
    rows.clear();
  }

  private Integer row(String name, String accessManagement, Integer participants) {
    Integer datasetId = datasetDAO.insertDataset(name, userId, null, null, null);
    executeSql(
        ("INSERT INTO dataset_search_document (dataset_id, document, access_management,"
                + " participant_count) VALUES (%d, '{\"datasetName\": \"doc\"}', %s, %s)")
            .formatted(
                datasetId,
                accessManagement == null ? "NULL" : "'" + accessManagement + "'",
                participants));
    rows.add(datasetId);
    return datasetId;
  }

  private List<Integer> page(String key, boolean descending, long offset, int limit) {
    return dao.findPage(rows, key, descending, rows, offset, limit);
  }

  @Test
  void withoutASortTheRowsComeInIdOrder() {
    Integer first = row("b", null, null);
    Integer second = row("a", null, null);

    assertEquals(List.of(first, second), page(null, false, 0, 10));
  }

  @Test
  void twoPagesWithTiedKeysNeitherRepeatNorSkipARow() {
    Integer studyId =
        studyDAO.insertStudy("same", "d", "pi", null, List.of(), true, userId, UUID.randomUUID());
    List<Integer> tied = new ArrayList<>();
    for (int i = 0; i < 5; i++) {
      Integer datasetId = row("dataset " + i, "open", 10);
      datasetDAO.updateStudyId(datasetId, studyId);
      tied.add(datasetId);
    }

    for (String key : List.of("studyName", "accessManagement", "participantCount")) {
      for (boolean descending : List.of(false, true)) {
        List<Integer> both = new ArrayList<>(page(key, descending, 0, 3));
        both.addAll(page(key, descending, 3, 3));
        assertEquals(tied, both, key + (descending ? " desc" : " asc"));
      }
    }
  }

  @Test
  void textComparesByBytesAndARowWithoutAValueComesLastInBothOrders() {
    Integer lower = row("apple", "open", null);
    Integer upper = row("Zebra", "controlled", null);
    Integer none = row("none", null, null);

    assertEquals(List.of(upper, lower), page("datasetName", false, 0, 2));
    assertEquals(List.of(lower, upper, none), page("accessManagement", true, 0, 10));
    assertEquals(List.of(upper, lower, none), page("accessManagement", false, 0, 10));
  }

  @Test
  void numbersSortAsNumbers() {
    Integer nine = row("a", null, 9);
    Integer ten = row("b", null, 10);
    Integer none = row("c", null, null);

    assertEquals(List.of(nine, ten, none), page("participantCount", false, 0, 10));
    assertEquals(List.of(ten, nine, none), page("participantCount", true, 0, 10));
  }

  @Test
  void theTextKeysReadTheLiveNames() {
    Integer studyA =
        studyDAO.insertStudy(
            "A study", "d", "pi", null, List.of(), true, userId, UUID.randomUUID());
    Integer studyB =
        studyDAO.insertStudy(
            "B study", "d", "pi", null, List.of(), true, userId, UUID.randomUUID());
    Integer dacA = dacDAO.createDac("A dac", "d", userId);
    Integer dacB = dacDAO.createDac("B dac", "d", userId);
    Integer first = row("x", null, null);
    Integer second = row("y", null, null);
    datasetDAO.updateStudyId(first, studyB);
    datasetDAO.updateStudyId(second, studyA);
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dacB, first));
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dacA, second));

    assertEquals(List.of(second, first), page("studyName", false, 0, 10));
    assertEquals(List.of(second, first), page("dac", false, 0, 10));
    assertEquals(List.of(second, first), page("datasetIdentifier", true, 0, 10));
  }

  @Test
  void aRowThatDoesNotReadTheKeySortsAsARowWithoutAValue() {
    Integer hidden = row("a", null, null);
    Integer shown = row("b", null, null);

    assertEquals(
        List.of(shown, hidden), dao.findPage(rows, "datasetName", false, List.of(shown), 0, 10));
  }

  @Test
  void theDocumentsComeByDatasetId() {
    Integer datasetId = row("a", null, null);

    assertEquals(
        Map.of(datasetId, "{\"datasetName\": \"doc\"}"), dao.findDocuments(List.of(datasetId)));
  }

  @Test
  void aDocumentKeepsOnlyTheFieldsOfTheCurrentStudyAndDac() {
    Integer studyId =
        studyDAO.insertStudy("s", "d", "pi", null, List.of(), true, userId, UUID.randomUUID());
    Integer dacId = dacDAO.createDac("dac", "d", userId);
    Integer current = row("current", null, null);
    Integer moved = row("moved", null, null);
    String document =
        """
        {"datasetName": "doc", "dacId": %d, "dac": {"dacId": %d, "dacEmail": "dac@example.org"},
         "dacApproval": true, "soApprovalModel": "PRE_AUTHORIZED", "instantApprovalEligible": true,
         "study": {"studyId": %d, "piName": "PI", "assets": {"models": [{"modelId": 1}]}}}"""
            .formatted(dacId, dacId, studyId);
    for (Integer id : List.of(current, moved)) {
      executeSql(
          "UPDATE dataset_search_document SET document = '%s' WHERE dataset_id = %d"
              .formatted(document, id));
    }
    executeSql(
        "UPDATE dataset SET study_id = %d, dac_id = %d WHERE dataset_id = %d"
            .formatted(studyId, dacId, current));

    Map<Integer, String> documents = dao.findDocuments(List.of(current, moved));

    assertEquals(
        JsonParser.parseString(
            """
            {"datasetName": "doc", "dacId": %d, "dac": {"dacId": %d, "dacEmail": "dac@example.org"},
             "dacApproval": true, "soApprovalModel": "PRE_AUTHORIZED", "instantApprovalEligible": true,
             "study": {"studyId": %d, "piName": "PI"}}"""
                .formatted(dacId, dacId, studyId)),
        JsonParser.parseString(documents.get(current)));
    assertEquals(
        JsonParser.parseString("{\"datasetName\": \"doc\"}"),
        JsonParser.parseString(documents.get(moved)));
  }

  @Test
  void aDatasetWithoutADacKeepsItsApprovalFields() {
    Integer id = row("no dac", null, null);
    String document =
        "{\"datasetName\": \"doc\", \"soApprovalModel\": \"PRE_AUTHORIZED\","
            + " \"instantApprovalEligible\": false}";
    executeSql(
        "UPDATE dataset_search_document SET document = '%s' WHERE dataset_id = %d"
            .formatted(document, id));

    assertEquals(
        JsonParser.parseString(document),
        JsonParser.parseString(dao.findDocuments(List.of(id)).get(id)));
  }

  @Test
  void anEmptyDacNameComesLastInBothOrders() {
    Integer none = row("x", null, null);
    Integer empty = row("y", null, null);
    Integer named = row("z", null, null);
    Integer emptyDac = dacDAO.createDac("", "d", userId);
    Integer namedDac = dacDAO.createDac("A dac", "d", userId);
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(emptyDac, empty));
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(namedDac, named));

    assertEquals(List.of(named, none, empty), page("dac", false, 0, 10));
    assertEquals(List.of(named, none, empty), page("dac", true, 0, 10));
  }
}
