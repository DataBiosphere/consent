package org.broadinstitute.consent.http.service.search;

import java.util.List;
import java.util.Locale;

/**
 * A typed search request that passed every check that needs no data (typed search contract,
 * sections 2 to 6). The target ids of the scope are not checked here; {@code
 * TypedSearchAuthorizationService} checks them.
 *
 * @param assetType The asset type of an {@code assets} request, null for each other view
 * @param search The search text, or null for no text match
 * @param sort The sort of the request, or null for the default sort of the view
 * @param page The page, with its defaults; null for the {@code counts} view
 * @param projection The projection, with the default of the scope; null for {@code counts}
 */
public record TypedSearchRequest(
    SearchView view,
    SearchAssetType assetType,
    SearchScope scope,
    String search,
    List<SearchFilter> filters,
    List<Facet> facets,
    Sort sort,
    Page page,
    String projection) {

  /** The buckets of a facet that names no size. */
  public static final int DEFAULT_FACET_SIZE = 10;

  /** The rows of a page that names no limit. */
  public static final int DEFAULT_PAGE_LIMIT = 25;

  public TypedSearchRequest {
    filters = List.copyOf(filters);
    facets = List.copyOf(facets);
  }

  /** The name of a view in a request and a message. */
  public static String viewName(SearchView view) {
    return view.name().toLowerCase(Locale.ROOT);
  }

  public record Facet(SearchKey key, int size) {}

  public record Sort(SearchKey key, boolean descending) {}

  public record Page(long offset, int limit) {}
}
