package org.broadinstitute.consent.http.service.dao;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO;
import org.broadinstitute.consent.http.db.DatasetSearchDocumentDAO.SearchRow;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The indexed search text follows the search row through each write. */
class DatasetSearchTextWritesTest extends DAOTestHelper {

  private Integer userId;
  private Integer datasetId;

  @BeforeEach
  void setUp() {
    userId = createUser().getUserId();
    datasetId = insertDataset("renal carcinoma");
  }

  private Integer insertDataset(String name) {
    return datasetDAO.insertDataset(
        name + " " + UUID.randomUUID(), userId, null, "{\"generalUse\": true}", null);
  }

  private void publish(Integer... ids) {
    jdbi.useTransaction(h -> DatasetPublication.publish(h, userId, List.of(ids)));
  }

  private void rename(String name) {
    executeSql("UPDATE dataset SET name = '%s' WHERE dataset_id = %d".formatted(name, datasetId));
  }

  /** The datasets with a value of the field that matches the text. */
  private List<Integer> matches(String fieldPath, String text) {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    """
                    SELECT dataset_id FROM dataset_search_text
                    WHERE field_path = :fieldPath
                      AND search_vector @@ dataset_phrase_prefix_query(:text)
                    ORDER BY dataset_id
                    """)
                .bind("fieldPath", fieldPath)
                .bind("text", text)
                .mapTo(Integer.class)
                .list());
  }

  private int textRows() {
    return jdbi.withHandle(
        h ->
            h.createQuery("SELECT count(*) FROM dataset_search_text WHERE dataset_id = :id")
                .bind("id", datasetId)
                .mapTo(Integer.class)
                .one());
  }

  /** Writes the document as it is, with no document builder, and the text of the two fields. */
  private void write(String document) {
    jdbi.useTransaction(
        h -> {
          DatasetSearchDocumentDAO dao = h.attach(DatasetSearchDocumentDAO.class);
          dao.writeRows(
              List.of(
                  new SearchRow(
                      datasetId, document, null, null, null, null, null, null, null, null)));
          dao.writeSearchText(List.of(datasetId), List.of("datasetName", "dataUse.primary.code"));
        });
  }

  @Test
  void aPublishWritesTheTextOfEachDataset() {
    Integer other = insertDataset("renal cyst");

    publish(datasetId, other);

    assertEquals(List.of(datasetId, other), matches("datasetName", "renal c"));
    assertEquals(List.of(datasetId), matches("datasetName", "renal car"));
    assertEquals(List.of(datasetId, other), matches("dataUse.primary.code", "GRU"));
  }

  @Test
  void aPublishWritesNoStudyFields() {
    Integer studyId =
        studyDAO.insertStudy(
            "study " + UUID.randomUUID(),
            "description",
            "Example Investigator",
            null,
            List.of("Genomic"),
            true,
            userId,
            UUID.randomUUID());
    datasetDAO.updateStudyId(datasetId, studyId);

    publish(datasetId);

    assertEquals(List.of(datasetId), matches("datasetName", "renal"));
    assertEquals(List.of(), matches("study.piName", "example inv"));
  }

  @Test
  void aSecondPublishReplacesTheText() {
    publish(datasetId);
    int rows = textRows();
    rename("cardiac cohort");

    publish(datasetId);

    assertEquals(List.of(), matches("datasetName", "renal"));
    assertEquals(List.of(datasetId), matches("datasetName", "cardiac"));
    assertEquals(rows, textRows());
  }

  @Test
  void aRemovalDeletesTheText() {
    publish(datasetId);
    assertTrue(textRows() > 0);

    jdbi.useTransaction(h -> DatasetPublication.remove(h, userId, List.of(datasetId)));

    assertEquals(0, textRows());
  }

  /** The backfill: a row from before the text table has no text until the admin rebuild. */
  @Test
  void aRebuildFillsTheTextOfARowWithoutIt() {
    publish(datasetId);
    executeSql("DELETE FROM dataset_search_text");

    assertTrue(new SearchRowServiceDAO(jdbi).rebuild(datasetId));

    assertEquals(List.of(datasetId), matches("datasetName", "renal car"));
  }

  @Test
  void eachValueIsItsOwnRowAndOtherFieldsHaveNone() {
    write(
        """
        {"datasetName": "renal", "secret": "hidden",
         "dataUse": {"primary": [{"code": "first tag"}, {"code": "second tag"}, {"code": "--"},
                                 {"code": null}, {"code": {"a": "nested"}}]}}
        """);

    assertEquals(3, textRows());
    assertEquals(List.of(datasetId), matches("dataUse.primary.code", "second ta"));
    assertEquals(List.of(), matches("dataUse.primary.code", "tag second"));
    assertEquals(List.of(), matches("dataUse.primary.code", "nested"));
  }

  @Test
  void aVeryLongValueDoesNotFailTheWriteOrHideAnotherValue() {
    String words =
        IntStream.range(0, 120_000).mapToObj(i -> "word" + i).collect(Collectors.joining(" "));

    write(
        "{\"datasetName\": \"%s\", \"dataUse\": {\"primary\": [{\"code\": \"last tag\"}]}}"
            .formatted(words));

    assertEquals(List.of(datasetId), matches("datasetName", "word0 word1"));
    assertEquals(List.of(datasetId), matches("dataUse.primary.code", "last tag"));
  }
}
