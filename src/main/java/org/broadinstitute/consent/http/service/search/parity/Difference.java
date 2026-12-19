package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * One difference between the two sides of a pair. Facet values in it are already passed through
 * {@link ReportValues#facetValue}.
 *
 * @param field The compared field: {@code ids}, {@code order}, {@code total}, {@code facets},
 *     {@code totals}, {@code counts}, or {@code refused} when the typed side refused the request
 * @param onlyEs The ids, or facet values, that only the ES side has
 * @param onlyTyped The ids, or facet values, that only the typed side has
 * @param es The ES number, for a number difference
 * @param typed The typed number, for a number difference
 * @param key The facet key, total or count that differs: {@code key/value} for the count of one
 *     facet bucket
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record Difference(
    String field, List<String> onlyEs, List<String> onlyTyped, Long es, Long typed, String key) {

  public Difference {
    onlyEs = List.copyOf(onlyEs);
    onlyTyped = List.copyOf(onlyTyped);
  }

  static Difference ids(List<String> onlyEs, List<String> onlyTyped) {
    return new Difference("ids", onlyEs, onlyTyped, null, null, null);
  }

  static Difference number(String field, Long es, Long typed, String key) {
    return new Difference(field, List.of(), List.of(), es, typed, key);
  }

  static Difference marker(String field) {
    return new Difference(field, List.of(), List.of(), null, null, null);
  }
}
