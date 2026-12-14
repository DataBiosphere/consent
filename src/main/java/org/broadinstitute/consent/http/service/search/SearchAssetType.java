package org.broadinstitute.consent.http.service.search;

import org.broadinstitute.consent.http.models.StudyAssets;

/**
 * The asset types of the {@code assets} view, one for each asset tab of the Data Library:
 * docs/plans/typed-search-assets-registry.md, section 1.
 */
public enum SearchAssetType {
  MODELS("models", StudyAssets.MODELS),
  WORKSPACES("workspaces", StudyAssets.WORKSPACES),
  BIOSPECIMENS("biospecimens", StudyAssets.BIOSPECIMENS),
  CLINICAL_TRIALS("clinical_trials", StudyAssets.CLINICAL_TRIALS),
  PUBLICATIONS("publications", StudyAssets.PUBLICATIONS),
  PRESENTATIONS("presentations", StudyAssets.PRESENTATIONS),
  INTELLECTUAL_PROPERTIES("intellectual_properties", StudyAssets.INTELLECTUAL_PROPERTIES),
  FUNDING_RESOURCES("funding_resources", StudyAssets.FUNDING);

  private final String typeName;
  private final String sourceList;

  SearchAssetType(String typeName, String sourceList) {
    this.typeName = typeName;
    this.sourceList = sourceList;
  }

  /** The {@code assetType} of the request, with regard to case. */
  public String typeName() {
    return typeName;
  }

  /** The list of {@code study.assets} in the search document that holds the rows of the type. */
  public String sourceList() {
    return sourceList;
  }
}
