package org.broadinstitute.consent.http.service.search;

import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

/**
 * The field sets of a row of the {@code datasets} view:
 * docs/plans/typed-search-datasets-registry.md, section 4. Each field is a named path of the search
 * document: no projection names a free-form map or a whole user object. The paths have no type
 * here; the projector that copies typed values comes in a later change. A new field, or a field
 * that moves to a different projection, shows data to more callers, so it needs the review that a
 * new response field gets.
 */
public enum DatasetProjection {
  LIBRARY("library", Fields.LIBRARY, Set.of()),
  SUBMISSION(
      "submission",
      Stream.concat(
              Fields.LIBRARY.stream(),
              Stream.of("createUserDisplayName", "study.dataCustodianEmail", "deletable"))
          .toList(),
      Set.of("createUserDisplayName", "study.dataCustodianEmail")),
  DAC_TABLE(
      "dacTable",
      List.of(
          "datasetId",
          "datasetIdentifier",
          "datasetName",
          "dacId",
          "dac.dacName",
          "dac.dacEmail",
          "dacApproval",
          "deletable",
          "hasInstitutionCertification",
          "dataUse",
          "dataLocation",
          "url",
          "createUserDisplayName",
          "submitter.displayName",
          "study.studyId",
          "study.studyName",
          "study.phsId",
          "study.description",
          "study.species",
          "study.piName",
          "study.dataTypes",
          "study.dataCustodianEmail",
          "study.dataSubmitterEmail"),
      Set.of(
          "createUserDisplayName",
          "submitter.displayName",
          "dac.dacEmail",
          "study.piName",
          "study.dataCustodianEmail",
          "study.dataSubmitterEmail")),
  DATA_USE(
      "dataUse", List.of("datasetId", "dacId", "dac.dacId", "dac.dacName", "dataUse"), Set.of()),
  SELECTION(
      "selection", List.of("datasetId", "accessManagement", "dacApproval", "dacId"), Set.of()),
  DETAIL(
      "detail",
      List.of(
          "datasetId",
          "datasetIdentifier",
          "datasetName",
          "accessManagement",
          "requestLocation",
          "dataLocation",
          "url",
          "participantCount",
          "dacId",
          "instantApprovalEligible",
          "dataUse",
          "study.studyName",
          "study.description",
          "study.phenotype",
          "study.piName",
          "study.dataCustodianEmail"),
      Set.of("study.piName", "study.dataCustodianEmail"));

  private final String projectionName;
  private final List<String> fields;
  private final Set<String> personalFields;

  DatasetProjection(String projectionName, List<String> fields, Set<String> personalFields) {
    this.projectionName = projectionName;
    this.fields = fields;
    this.personalFields = personalFields;
  }

  /** The name in the request, with regard to case. */
  public String projectionName() {
    return projectionName;
  }

  /** The fields of a row, in the order of the registry document. */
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
            "datasetId",
            "datasetIdentifier",
            "datasetName",
            "study.studyId",
            "study.studyName",
            "accessManagement",
            "dacApproval",
            "requestLocation",
            "soApprovalModel",
            "participantCount",
            "dacId",
            "dac.dacName",
            "dataLocation",
            "url",
            "instantApprovalEligible",
            "dataUse");
  }
}
