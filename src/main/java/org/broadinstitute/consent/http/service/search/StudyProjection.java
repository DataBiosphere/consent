package org.broadinstitute.consent.http.service.search;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The field sets of a row of the {@code studies} view: docs/plans/typed-search-studies.md, section
 * 5. A study row is an aggregate of the datasets that match, so its fields are names of the row and
 * not paths of one search document.
 */
public enum StudyProjection {
  LIBRARY("library", Fields.LIBRARY, Set.of("piName")),
  SUBMISSION(
      "submission",
      Stream.concat(Fields.LIBRARY.stream(), Stream.of("dataCustodianEmail")).toList(),
      Set.of("piName", "dataCustodianEmail")),
  HEADER(
      "header",
      List.of(
          "studyId",
          "studyName",
          "studyDescription",
          "dataTypes",
          "piName",
          "phenotype",
          "species",
          "dataCustodianEmail",
          "datasetCount",
          "totalParticipants"),
      Set.of("piName", "dataCustodianEmail"));

  private final String projectionName;
  private final List<String> fields;
  private final Set<String> personalFields;

  StudyProjection(String projectionName, List<String> fields, Set<String> personalFields) {
    this.projectionName = projectionName;
    this.fields = fields;
    this.personalFields = personalFields;
  }

  /** The name in the request, with regard to case. */
  public String projectionName() {
    return projectionName;
  }

  /** The fields of a row, in the order of the studies document. */
  public List<String> fields() {
    return fields;
  }

  /** The fields that hold personal data (design section 3.1a). Each is one of {@link #fields}. */
  public Set<String> personalFields() {
    return personalFields;
  }

  /** An enum constant cannot read a static field of its own enum, so the shared list is here. */
  private static final class Fields {
    static final List<String> LIBRARY =
        List.of(
            "studyId",
            "studyName",
            "studyDescription",
            "piName",
            "species",
            "phenotype",
            "dataTypes",
            "dataUseCodes",
            "accessTypes",
            "datasetCount",
            "totalParticipants",
            "datasetIds",
            "modelCount",
            "workspaceCount");
  }
}
