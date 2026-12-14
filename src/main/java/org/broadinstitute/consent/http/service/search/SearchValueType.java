package org.broadinstitute.consent.http.service.search;

/**
 * The type of one value of a search key. A key that holds a list has this type for each element.
 */
public enum SearchValueType {
  TEXT,
  NUMBER,
  BOOLEAN,
  /** A date in the form YYYY-MM-DD. The assets store their dates as text. */
  DATE
}
