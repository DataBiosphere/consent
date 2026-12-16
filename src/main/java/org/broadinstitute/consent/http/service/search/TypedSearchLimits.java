package org.broadinstitute.consent.http.service.search;

/**
 * The limits of one typed search request (typed search contract, section 6).
 *
 * @param maxBodyBytes The request body, in bytes (413)
 * @param maxPageLimit The rows of one page
 * @param maxScopeIds The ids or identifiers of a scope list
 * @param maxFilters The filters of one request
 * @param maxFilterValues The values of all the filters together
 * @param maxTextLength The characters of the search text, of each filter value, and of each dataset
 *     identifier of a scope
 * @param maxFacetSize The buckets of one facet
 */
public record TypedSearchLimits(
    int maxBodyBytes,
    int maxPageLimit,
    int maxScopeIds,
    int maxFilters,
    int maxFilterValues,
    int maxTextLength,
    int maxFacetSize) {

  public static final TypedSearchLimits DEFAULT =
      new TypedSearchLimits(1_048_576, 10_000, 10_000, 1_024, 1_024, 1_000, 10_000);
}
