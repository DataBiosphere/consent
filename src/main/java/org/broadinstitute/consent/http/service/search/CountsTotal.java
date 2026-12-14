package org.broadinstitute.consent.http.service.search;

import java.util.Optional;

/**
 * The totals of the {@code counts} view, in the order of the response:
 * docs/plans/typed-search-counts.md, section 2. Each total equals the {@code total} of its view for
 * the same scope, search, and filters, so it uses the rules of that view. The response has numbers
 * only: no row, no facet bucket, and no field of a document.
 */
public enum CountsTotal {
  STUDIES("studies", SearchView.STUDIES, null),
  DATASETS("datasets", SearchView.DATASETS, null),
  MODELS(SearchAssetType.MODELS),
  WORKSPACES(SearchAssetType.WORKSPACES),
  CLINICAL_TRIALS(SearchAssetType.CLINICAL_TRIALS),
  BIOSPECIMENS(SearchAssetType.BIOSPECIMENS),
  PUBLICATIONS(SearchAssetType.PUBLICATIONS),
  PRESENTATIONS(SearchAssetType.PRESENTATIONS),
  INTELLECTUAL_PROPERTIES(SearchAssetType.INTELLECTUAL_PROPERTIES),
  FUNDING_RESOURCES(SearchAssetType.FUNDING_RESOURCES);

  private final String totalName;
  private final SearchView view;
  private final SearchAssetType assetType;

  CountsTotal(SearchAssetType assetType) {
    this(assetType.typeName(), SearchView.ASSETS, assetType);
  }

  CountsTotal(String totalName, SearchView view, SearchAssetType assetType) {
    this.totalName = totalName;
    this.view = view;
    this.assetType = assetType;
  }

  /** The name of the total in the response, which is the tab key of duos-ui. */
  public String totalName() {
    return totalName;
  }

  /** The view whose {@code total} the number equals. */
  public SearchView view() {
    return view;
  }

  /** The asset type of an asset total. Its row filter keys apply to the rows of the type. */
  public Optional<SearchAssetType> assetType() {
    return Optional.ofNullable(assetType);
  }
}
