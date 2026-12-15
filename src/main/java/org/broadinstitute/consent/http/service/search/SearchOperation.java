package org.broadinstitute.consent.http.service.search;

/**
 * What a search can do with a field. A field that a response does not return can still show its
 * value through a filter, a facet, a sort order, or a text match, so the registry permits each
 * operation by itself (design section 7.2).
 */
public enum SearchOperation {
  /** A response row holds the field. A projection names the fields, not a request key. */
  RETURN("return"),
  FILTER("filter"),
  SORT("sort"),
  FACET("facet"),
  /** The {@code search} text matches the field. The server selects the fields, not the request. */
  SEARCH("search");

  private final String label;

  SearchOperation(String label) {
    this.label = label;
  }

  /** The name of the operation in an error message. */
  public String label() {
    return label;
  }
}
