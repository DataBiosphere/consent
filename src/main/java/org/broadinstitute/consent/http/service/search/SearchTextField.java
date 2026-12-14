package org.broadinstitute.consent.http.service.search;

/**
 * A field of the search document that the {@code search} text matches. The server selects these
 * fields: a request cannot name one. {@link DatasetRowClass#searchFields} is the one place that
 * says which of them a row matches.
 */
public interface SearchTextField {

  /** The field of the search document, as the document builder names it. */
  String path();

  /** Whether the field holds personal data. */
  boolean personal();
}
