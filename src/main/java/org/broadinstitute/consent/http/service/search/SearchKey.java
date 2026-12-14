package org.broadinstitute.consent.http.service.search;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * One key that a search request can name in a filter, a sort, or a facet. The server owns the list
 * of keys: a request cannot name a field of the search document.
 */
public sealed interface SearchKey
    permits DatasetSearchKey, StudySortKey, AssetFilterKey, AssetSortKey {

  /** The name in the request, with regard to case. */
  String key();

  SearchValueType type();

  /** Whether the key holds a list. A filter then matches a row if one element matches. */
  boolean list();

  /** The match of a filter on the key. Empty when the key permits no filter. */
  Optional<SearchFilterMatch> filterMatch();

  /**
   * The operations that a request can use the key for. An operation not in the set is denied. The
   * set is an upper limit: the view and the asset type of the request can deny an operation in it.
   */
  Set<SearchOperation> operations();

  /**
   * The fields of the search document that the key reads, as the document builder names them. A
   * query can read the same field from a typed column or a live table. These paths say which data
   * an operation on the key can show.
   */
  List<String> paths();
}
