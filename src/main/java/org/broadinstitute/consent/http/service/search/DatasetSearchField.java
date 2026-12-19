package org.broadinstitute.consent.http.service.search;

/**
 * The fields of the search document that the {@code search} text matches for a dataset:
 * docs/plans/typed-search-datasets-registry.md, section 2, and the fields that the study type adds
 * (docs/plans/typed-search-studies.md, section 3). The server selects these fields: a request
 * cannot name one. {@link AssetSearchField} has the search fields of the asset types.
 *
 * <p>A text match shows that a value belongs to a row, also when the row does not return the field.
 * Today the search matches the two personal fields in each scope, and this list keeps that. Product
 * has not confirmed it (DT-4503, point O4). To end the match, remove the field here or limit it in
 * {@link DatasetRowClass#searchFields}.
 *
 * <p>A change to the search fields can need a rebuild of the stored search text: see {@code
 * DatasetPublication}.
 */
public enum DatasetSearchField implements SearchTextField {
  DATASET_NAME("datasetName", false),
  DATASET_IDENTIFIER("datasetIdentifier", false),
  DATA_LOCATION("dataLocation", false),
  DATA_USE_PRIMARY("dataUse.primary.code", false),
  DATA_USE_SECONDARY("dataUse.secondary.code", false),
  STUDY_DESCRIPTION("study.description", false),
  STUDY_NAME("study.studyName", false),
  STUDY_SPECIES("study.species", false),
  STUDY_PI_NAME("study.piName", true),
  STUDY_DATA_CUSTODIAN_EMAIL("study.dataCustodianEmail", true),
  STUDY_DATA_TYPES("study.dataTypes", false),
  DAC_NAME("dac.dacName", false),
  STUDY_PHENOTYPE("study.phenotype", false),
  /** The one field from the free-form study map. No search reads the map as a whole. */
  STUDY_TAGS("study.data.tags", false);

  private final String path;
  private final boolean personal;

  DatasetSearchField(String path, boolean personal) {
    this.path = path;
    this.personal = personal;
  }

  @Override
  public String path() {
    return path;
  }

  /** Whether the field holds personal data (design section 3.1a). */
  @Override
  public boolean personal() {
    return personal;
  }
}
