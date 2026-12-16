package org.broadinstitute.consent.http.service.search;

import java.util.List;
import java.util.Map;

/** The response envelopes of typed search (typed search contract, section 7). */
public sealed interface TypedSearchResponse {

  /**
   * The {@code datasets}, {@code studies} and {@code assets} views.
   *
   * @param results Plain rows with the fields of the projection, without null values
   * @param facets One entry for each requested facet key
   */
  record Rows(
      String view,
      long total,
      TypedSearchRequest.Page page,
      List<Map<String, Object>> results,
      Map<String, List<FacetBucket>> facets)
      implements TypedSearchResponse {}

  /** The {@code counts} view: one exact total for each name. */
  record Counts(String view, Map<String, Long> totals) implements TypedSearchResponse {}

  record FacetBucket(String value, long count) {}
}
