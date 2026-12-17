package org.broadinstitute.consent.http.service.search;

/**
 * Where one operation on a key gets its value. The changeset of the {@code dataset_search_document}
 * table gives the rule.
 */
public enum SearchKeySource {
  /**
   * The search document of the dataset. A typed column of the table can hold a copy of a filter
   * value, which is a filter value only.
   */
  DOCUMENT,
  /**
   * A live table. The {@code dac} filter and facet read the name that the DAC has now, through the
   * DAC id of the row, and so do the {@code datasets} sorts on a name or the identifier. The name
   * in the document becomes stale after a DAC gets a new name.
   */
  LIVE_TABLE,
  /** A value that the server computes from the datasets that match. */
  COMPUTED
}
