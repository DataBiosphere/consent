package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.DatasetProjection.DAC_TABLE;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.DATA_USE;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.DETAIL;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.LIBRARY;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.DAC_MEMBER_ONLY;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.FULL;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.SUBMITTED_DAR_ONLY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.broadinstitute.consent.http.enumeration.SoApprovalModel;
import org.broadinstitute.consent.http.models.elastic_search.DacTerm;
import org.broadinstitute.consent.http.models.elastic_search.DatasetTerm;
import org.broadinstitute.consent.http.models.elastic_search.StudyTerm;
import org.broadinstitute.consent.http.models.elastic_search.UserTerm;
import org.broadinstitute.consent.http.models.ontology.DataUseSummary;
import org.broadinstitute.consent.http.models.ontology.DataUseTerm;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DatasetRowProjectorTest {

  /** A document with a value for each field of each projection, and fields that none returns. */
  private static final String DOCUMENT =
      """
      {
        "datasetId": 10, "createUserId": 99, "createUserDisplayName": "Test Creator",
        "datasetIdentifier": "DUOS-000010", "deletable": true, "datasetName": "Test Dataset",
        "participantCount": 1200, "dataLocation": "Test Location",
        "url": "https://example.org/data", "requestLocation": "https://example.org/request",
        "dacId": 3, "dacApproval": true, "accessManagement": "controlled",
        "soApprovalModel": "PER_DAR", "instantApprovalEligible": false,
        "hasInstitutionCertification": true,
        "dataUse": {
          "primary": [ { "code": "GRU", "description": "General use", "internal": "x" } ],
          "secondary": [ { "code": "NPU", "description": "Not for profit" } ],
          "internal": "x"
        },
        "study": {
          "studyId": 7, "studyName": "Test Study", "description": "A test study.",
          "phsId": "phs000001", "phenotype": "Test phenotype", "species": "Human",
          "piName": "Test Investigator", "dataSubmitterEmail": "submitter@example.org",
          "dataSubmitterId": 99, "dataCustodianEmail": ["custodian@example.org"],
          "publicVisibility": false, "dataTypes": ["WGS", "RNA-seq"],
          "assets": { "models": [ { "maintainer": { "email": "maintainer@example.org" } } ] },
          "data": { "tags": ["tag"], "secret": "x" }
        },
        "submitter": {
          "userId": 99, "displayName": "Test Submitter", "institution": { "name": "Test" }
        },
        "updateUser": { "userId": 98, "displayName": "Test Updater" },
        "dac": { "dacId": 3, "dacName": "Test DAC", "dacEmail": "dac@example.org" },
        "data": { "secret": "x" }
      }
      """;

  private static JsonObject document() {
    return JsonParser.parseString(DOCUMENT).getAsJsonObject();
  }

  private static JsonObject json(String text) {
    return JsonParser.parseString(text).getAsJsonObject();
  }

  /** The paths of the leaf values of a row. {@code dataUse} counts as one field. */
  private static Set<String> paths(JsonObject row) {
    Set<String> paths = new TreeSet<>();
    collect("", row, paths);
    return paths;
  }

  private static void collect(String prefix, JsonObject object, Set<String> paths) {
    for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
      String path = prefix + entry.getKey();
      if (entry.getValue().isJsonObject() && !path.equals("dataUse")) {
        collect(path + ".", entry.getValue().getAsJsonObject(), paths);
      } else {
        paths.add(path);
      }
    }
  }

  @ParameterizedTest
  @EnumSource(DatasetProjection.class)
  void testFullRowHasExactlyTheFieldsOfTheProjection(DatasetProjection projection) {
    JsonObject row = DatasetRowProjector.project(document(), projection, FULL);

    assertEquals(new TreeSet<>(projection.fields()), paths(row));
  }

  @Test
  void testLibraryRowHasTheShapeOfTheExamples() {
    JsonObject expected =
        json(
            """
            {
              "datasetId": 10, "datasetIdentifier": "DUOS-000010", "datasetName": "Test Dataset",
              "study": { "studyId": 7, "studyName": "Test Study" },
              "accessManagement": "controlled", "dacApproval": true,
              "requestLocation": "https://example.org/request", "soApprovalModel": "PER_DAR",
              "participantCount": 1200, "dacId": 3, "dac": { "dacName": "Test DAC" },
              "dataLocation": "Test Location", "url": "https://example.org/data",
              "instantApprovalEligible": false,
              "dataUse": {
                "primary": [ { "code": "GRU", "description": "General use" } ],
                "secondary": [ { "code": "NPU", "description": "Not for profit" } ]
              }
            }
            """);

    assertEquals(expected, DatasetRowProjector.project(document(), LIBRARY, FULL));
  }

  @Test
  void testMemberRowHasNoPersonalFieldAndNoEmptyObject() {
    JsonObject row = DatasetRowProjector.project(document(), DAC_TABLE, DAC_MEMBER_ONLY);

    Set<String> expected = new TreeSet<>(DAC_TABLE.fields());
    expected.removeAll(DAC_TABLE.personalFields());
    assertEquals(expected, paths(row));
    assertFalse(row.has("submitter"));
    assertEquals(json("{ \"dacName\": \"Test DAC\" }"), row.get("dac"));
  }

  @Test
  void testDarGrantRowReturnsTheDataUseProjection() {
    JsonObject row = DatasetRowProjector.project(document(), DATA_USE, SUBMITTED_DAR_ONLY);

    assertEquals(new TreeSet<>(DATA_USE.fields()), paths(row));
  }

  /** The dataset page answers 404 for such a row. The projector does not build an empty row. */
  @Test
  void testRowThatTheProjectionCannotReadIsRefused() {
    JsonObject document = document();

    assertThrows(
        IllegalArgumentException.class,
        () -> DatasetRowProjector.project(document, DETAIL, SUBMITTED_DAR_ONLY));
  }

  /** A value of a different type is left out, so an object in place of a text is not returned. */
  @Test
  void testValueOfTheWrongTypeIsAbsent() {
    JsonObject document =
        json(
            """
            {
              "datasetId": "10", "datasetName": { "secret": "x" }, "participantCount": 12.5,
              "dacApproval": "true", "accessManagement": ["controlled"], "url": 5,
              "study": {
                "studyName": ["x"], "piName": { "secret": "x" },
                "dataCustodianEmail": ["custodian@example.org", { "secret": "x" }, 5, ""],
                "description": "A test study."
              },
              "dataUse": { "primary": [ { "code": 5 }, "GRU", { "code": "HMB" } ], "secondary": "x" }
            }
            """);

    JsonObject expected =
        json(
            """
            {
              "study": {
                "dataCustodianEmail": ["custodian@example.org"], "description": "A test study."
              },
              "dataUse": { "primary": [ { "code": "HMB" } ], "secondary": [] }
            }
            """);
    assertEquals(expected, DatasetRowProjector.project(document, DETAIL, FULL));
  }

  /** A row has no null, no empty text, and no empty list. Only dataUse is always present. */
  @Test
  void testFieldWithoutAValueIsAbsent() {
    JsonObject document =
        json(
            """
            {
              "datasetId": 10, "datasetName": "", "url": null, "dac": null, "study": "x",
              "accessManagement": "open"
            }
            """);

    JsonObject expected =
        json(
            """
            {
              "datasetId": 10, "accessManagement": "open",
              "dataUse": { "primary": [], "secondary": [] }
            }
            """);
    assertEquals(expected, DatasetRowProjector.project(document, DETAIL, FULL));
    assertEquals(
        json("{ \"dataUse\": { \"primary\": [], \"secondary\": [] } }"),
        DatasetRowProjector.project(new JsonObject(), DATA_USE, FULL));
  }

  @Test
  void testProjectionDoesNotChangeTheDocument() {
    JsonObject document = document();

    DatasetRowProjector.project(document, DAC_TABLE, FULL);

    assertEquals(document(), document);
  }

  /**
   * The document of the search table is a {@link DatasetTerm} that the publication code writes with
   * this Gson instance. Each field name and value type of a projection must agree with it.
   */
  @Test
  void testRowOfADocumentFromTheWriterHasEachField() {
    StudyTerm study = new StudyTerm();
    study.setStudyId(7);
    study.setStudyName("Test Study");
    study.setPhsId("phs000001");
    study.setDescription("A test study.");
    study.setSpecies("Human");
    study.setPhenotype("Test phenotype");
    study.setPiName("Test Investigator");
    study.setDataTypes(List.of("WGS"));
    study.setDataCustodianEmail(List.of("custodian@example.org"));
    study.setDataSubmitterEmail("submitter@example.org");
    DatasetTerm term = new DatasetTerm();
    term.setDatasetId(10);
    term.setDatasetIdentifier("DUOS-000010");
    term.setDatasetName("Test Dataset");
    term.setCreateUserDisplayName("Test Creator");
    term.setDeletable(false);
    term.setParticipantCount(1200);
    term.setDataLocation("Test Location");
    term.setUrl("https://example.org/data");
    term.setRequestLocation("https://example.org/request");
    term.setDacId(3);
    term.setDacApproval(true);
    term.setAccessManagement("controlled");
    term.setSoApprovalModel(SoApprovalModel.values()[0]);
    term.setInstantApprovalEligible(false);
    term.setHasInstitutionCertification(true);
    term.setDataUse(new DataUseSummary(List.of(new DataUseTerm("GRU", "General use")), List.of()));
    term.setStudy(study);
    term.setSubmitter(new UserTerm(99, "Test Submitter", null));
    term.setDac(new DacTerm(3, "Test DAC", "dac@example.org"));
    JsonObject written = json(GsonUtil.getInstance().toJson(term));

    for (DatasetProjection projection : DatasetProjection.values()) {
      JsonObject row = DatasetRowProjector.project(written, projection, FULL);

      assertEquals(new TreeSet<>(projection.fields()), paths(row), projection.toString());
    }
    assertEquals(
        json(
            "{ \"primary\": [ { \"code\": \"GRU\", \"description\": \"General use\" } ], \"secondary\": [] }"),
        DatasetRowProjector.project(written, DATA_USE, FULL).get("dataUse"));
  }
}
