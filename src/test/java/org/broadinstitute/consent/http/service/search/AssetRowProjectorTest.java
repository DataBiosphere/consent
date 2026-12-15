package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchAssetType.BIOSPECIMENS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.MODELS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PRESENTATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PUBLICATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.WORKSPACES;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.broadinstitute.consent.http.models.elastic_search.StudyTerm;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class AssetRowProjectorTest {

  /** A study with entries that hold the fields of a row and fields that no row returns. */
  private static final String DOCUMENT =
      """
      {
        "datasetId": 10,
        "study": {
          "studyId": 7, "studyName": "Test Study", "piName": "Test Investigator",
          "assets": {
            "models": [
              { "name": "No Id Model" },
              {
                "modelId": 45, "studyId": "7", "duosIdentifier": "DUOS-M-000045",
                "name": "Test Model", "cloud": "GCP", "tags": ["a", 5, "b"],
                "maintainer": { "name": "Test Maintainer", "email": "m@example.org", "phone": "1" },
                "accessManagement": "controlled",
                "dataUse": { "generalUse": true },
                "dataUseSummary": {
                  "primary": [ { "code": "GRU", "description": "General use", "internal": "x" } ]
                },
                "internalNote": "x"
              },
              { "modelId": 46, "accessManagement": "by request", "name": 12 },
              { "modelId": 4.5, "name": "Fraction Id Model" }
            ],
            "workspaces": [ { "workspaceId": 9, "name": "Test Workspace", "access": "old" } ],
            "biospecimens": [
              {
                "biospecimenId": 301, "sampleId": "S-0001", "donorId": "D-17",
                "postMortemInterval": { "value": 2.5, "unit": "HOURS", "note": "x" },
                "sex": "FEMALE", "age": 54, "race": "Test", "countryOfOrigin": "Test",
                "extractedDiagnoses": ["Test"]
              }
            ],
            "publications": [
              {
                "publicationId": "PUB-1", "title": "Test Publication", "citation": true,
                "authors": [
                  { "name": "Test Author", "orcId": "0000-0000-0000-0000" },
                  { "orcId": "0000-0000-0000-0001" },
                  "Text Author"
                ]
              }
            ],
            "presentations": [
              "not an object",
              {
                "presentationId": "PRES-1", "title": "Test Talk", "authors": "Test Author",
                "presenter": { "name": "Test Presenter", "email": "p@example.org" },
                "citation": "true"
              }
            ]
          }
        }
      }
      """;

  private static JsonObject json(String text) {
    return JsonParser.parseString(text).getAsJsonObject();
  }

  private static JsonObject row(SearchAssetType assetType, int position) {
    return AssetRowProjector.project(assetType, json(DOCUMENT), position).orElseThrow();
  }

  @Test
  void testModelRowHasOnlyTheRowFieldsAsTypedValues() {
    assertEquals(
        json(
            """
            {
              "studyId": 7, "studyName": "Test Study", "assetKey": "id:45", "modelId": 45,
              "duosIdentifier": "DUOS-M-000045", "name": "Test Model", "cloud": "GCP",
              "maintainer": { "name": "Test Maintainer", "email": "m@example.org" },
              "tags": ["a", "b"], "accessManagement": "controlled",
              "dataUse": {
                "primary": [ { "code": "GRU", "description": "General use" } ], "secondary": []
              }
            }
            """),
        row(MODELS, 1));
  }

  /**
   * A value of the wrong type is absent, and so is an access management value that is not valid.
   */
  @Test
  void testWrongValuesAreAbsentAndDataUseIsAlwaysPresent() {
    assertEquals(
        json(
            """
            {
              "studyId": 7, "studyName": "Test Study", "assetKey": "id:46", "modelId": 46,
              "dataUse": { "primary": [], "secondary": [] }
            }
            """),
        row(MODELS, 2));
  }

  /** A workspace row has the empty data use when consent derives no summary. */
  @Test
  void testDataUseIsOnlyInAModelOrWorkspaceRow() {
    assertEquals(
        json(
            """
            {
              "studyId": 7, "studyName": "Test Study", "assetKey": "id:9", "workspaceId": 9,
              "name": "Test Workspace", "dataUse": { "primary": [], "secondary": [] }
            }
            """),
        row(WORKSPACES, 0));
    assertFalse(row(BIOSPECIMENS, 0).has("dataUse"));
    assertFalse(row(PUBLICATIONS, 0).has("dataUse"));
  }

  @Test
  void testBiospecimenRowHasNoDonorFieldButTheDonorId() {
    assertEquals(
        json(
            """
            {
              "studyId": 7, "studyName": "Test Study", "assetKey": "id:301",
              "biospecimenId": 301, "sampleId": "S-0001", "donorId": "D-17",
              "postMortemInterval": { "value": 2.5, "unit": "HOURS" }
            }
            """),
        row(BIOSPECIMENS, 0));
  }

  @Test
  void testPublicationRowHasTheAuthorNamesOnly() {
    assertEquals(
        json(
            """
            {
              "studyId": 7, "studyName": "Test Study", "assetKey": "pos:0",
              "publicationId": "PUB-1", "title": "Test Publication", "citation": true,
              "authors": [ { "name": "Test Author" } ]
            }
            """),
        row(PUBLICATIONS, 0));
  }

  @Test
  void testPresentationRowHasNoAuthorsAndNoPresenterEmail() {
    assertEquals(
        json(
            """
            {
              "studyId": 7, "studyName": "Test Study", "assetKey": "pos:1",
              "presentationId": "PRES-1", "title": "Test Talk",
              "presenter": { "name": "Test Presenter" }
            }
            """),
        row(PRESENTATIONS, 1));
  }

  /** A model, workspace, or biospecimen entry without an integer record id is not a row. */
  @Test
  void testEntryWithoutAnIntegerRecordIdIsNotARow() {
    JsonObject document = json(DOCUMENT);

    assertEquals(Optional.empty(), AssetRowProjector.project(MODELS, document, 0));
    assertEquals(Optional.empty(), AssetRowProjector.project(MODELS, document, 3));
  }

  /** The writer gives a record id from 1 to 2147483647, so another number is not a row key. */
  @ParameterizedTest
  @ValueSource(strings = {"0", "-1", "2147483648"})
  void testEntryWithARecordIdOutOfRangeIsNotARow(String id) {
    JsonObject document =
        json(
            """
            { "study": { "studyId": 7, "assets": { "models": [ { "modelId": %s } ] } } }
            """
                .formatted(id));

    assertEquals(Optional.empty(), AssetRowProjector.project(MODELS, document, 0));
  }

  /** Each row has the study id: the asset key alone does not identify a row. */
  @Test
  void testDocumentWithoutAStudyIdHasNoRow() {
    JsonObject document =
        json(
            """
            { "study": { "studyName": "Test Study", "assets": { "publications": [ {} ] } } }
            """);

    assertEquals(Optional.empty(), AssetRowProjector.project(PUBLICATIONS, document, 0));
  }

  @Test
  void testNoEntryAtThePositionIsNotARow() {
    JsonObject document = json(DOCUMENT);

    assertEquals(Optional.empty(), AssetRowProjector.project(MODELS, document, 4));
    assertEquals(Optional.empty(), AssetRowProjector.project(MODELS, document, -1));
    assertEquals(Optional.empty(), AssetRowProjector.project(PRESENTATIONS, document, 0));
    assertEquals(Optional.empty(), AssetRowProjector.project(WORKSPACES, document, 1));
    assertEquals(Optional.empty(), AssetRowProjector.project(MODELS, json("{}"), 0));
  }

  /** The row never has a field that is not a row field of its type. */
  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testRowOfTheRealWriterHasOnlyRowFields(SearchAssetType assetType) {
    Map<String, Object> entry =
        Map.of(
            "modelId",
            1,
            "workspaceId",
            1,
            "biospecimenId",
            1,
            "title",
            "Test Title",
            "funderName",
            "Test Funder",
            "sex",
            "FEMALE",
            "studyId",
            "7",
            "tags",
            List.of("a"),
            "secret",
            Map.of("a", "b"));
    StudyTerm study = new StudyTerm();
    study.setStudyId(7);
    study.setStudyName("Test Study");
    study.setAssets(Map.of(assetType.sourceList(), List.of(entry)));
    DatasetTerm term = new DatasetTerm();
    term.setStudy(study);
    JsonObject written = json(GsonUtil.getInstance().toJson(term));

    JsonObject row = AssetRowProjector.project(assetType, written, 0).orElseThrow();

    List<String> permitted =
        AssetRowField.of(assetType).stream().map(field -> field.name().split("\\.")[0]).toList();
    for (String name : row.keySet()) {
      assertTrue(
          List.of("studyId", "studyName", "assetKey").contains(name) || permitted.contains(name),
          name);
    }
    assertEquals(7, row.get("studyId").getAsInt());
    switch (assetType) {
      case CLINICAL_TRIALS, INTELLECTUAL_PROPERTIES, PUBLICATIONS, PRESENTATIONS ->
          assertEquals("Test Title", row.get("title").getAsString());
      case FUNDING_RESOURCES -> assertEquals("Test Funder", row.get("funderName").getAsString());
      default -> assertTrue(row.get("assetKey").getAsString().startsWith("id:"));
    }
    assertFalse(row.has("sex"));
    assertFalse(row.has("secret"));
  }
}
