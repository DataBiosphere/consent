package org.broadinstitute.consent.http.service.search;

import org.broadinstitute.consent.http.models.VisibleDatasetRules.Scope;

/**
 * The checks of a {@code counts} request: docs/plans/typed-search-counts.md, section 1. The view
 * has the library and owned-by-me scopes, as the {@code assets} view has. It takes the filter keys
 * of the other views ({@link SearchFieldRegistry#require} with {@link SearchView#COUNTS}), and it
 * has no facet, no sort, and no projection.
 *
 * <p>The two scopes have no DAC table projection and no submitted DAR grant, but a dataset row can
 * be a row that the user sees only as the creator of the dataset ({@link
 * DatasetRowClass#DATASET_CREATOR_ONLY}). So a query must apply the row classes before it counts,
 * or the dataset total can show an asset that stays hidden from that user.
 */
public final class CountsViewPolicy {

  private CountsViewPolicy() {}

  /**
   * Checks that the view accepts the scope. The endpoint must call this before it authorizes the
   * scope: a scope that the view does not accept gets a 400, also for a user who cannot use it.
   *
   * @throws SearchFieldException for the study scope, the DAC scope, and the dataset scopes
   * @throws IllegalArgumentException for a scope that no search request sends
   */
  public static void requireScope(Scope scope) {
    AssetViewPolicy.libraryScopeName("counts", scope);
  }
}
