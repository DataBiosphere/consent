package org.broadinstitute.consent.http.service.search;

/** How a filter on a key matches a row (typed search contract, section 4). */
public enum SearchFilterMatch {
  /** The value is equal to one of the filter values, with regard to case. */
  ONE_OF,
  /** The value is equal to one of the filter values, without regard to case. */
  ONE_OF_IGNORE_CASE,
  /** The value contains one of the filter values, without regard to case. */
  CONTAINS,
  /** The value is in the range of the filter. The filter has no list of values. */
  RANGE
}
