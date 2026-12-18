package org.broadinstitute.consent.http.service;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.db.AssetFilterDAO;
import org.broadinstitute.consent.http.db.TypedDatasetRowDAO;
import org.broadinstitute.consent.http.service.TypedSearchQueries.QueryBudget;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.AssetFilterKey;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetProjection;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.DatasetRowProjector;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.broadinstitute.consent.http.service.search.SearchFilter;
import org.broadinstitute.consent.http.service.search.SearchOperation;
import org.broadinstitute.consent.http.service.search.SearchScope;
import org.broadinstitute.consent.http.service.search.SearchView;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse;
import org.jdbi.v3.core.Jdbi;

/**
 * The reader of the {@code datasets} view (docs/plans/typed-search-datasets-registry.md): the
 * visible datasets of the scope, each with its row class, narrowed by the search text and the
 * filters, then one sorted page, its total and its facets.
 */
public class TypedDatasetService {

  private final VisibleDatasetService visibleDatasetService;
  private final TypedDatasetFilterService typedDatasetFilterService;
  private final TypedSearchTextService typedSearchTextService;
  private final AssetFilterDAO assetFilterDAO;
  private final TypedDatasetRowDAO typedDatasetRowDAO;

  public TypedDatasetService(
      Jdbi jdbi,
      VisibleDatasetService visibleDatasetService,
      TypedDatasetFilterService typedDatasetFilterService,
      TypedSearchTextService typedSearchTextService) {
    this.visibleDatasetService = visibleDatasetService;
    this.typedDatasetFilterService = typedDatasetFilterService;
    this.typedSearchTextService = typedSearchTextService;
    this.assetFilterDAO = jdbi.onDemand(AssetFilterDAO.class);
    this.typedDatasetRowDAO = jdbi.onDemand(TypedDatasetRowDAO.class);
  }

  /**
   * Run it with {@link TypedSearchQueries#run}, so that its queries read one snapshot.
   *
   * @param queries The budget of the request, which this method spends before each query
   */
  public TypedSearchResponse.Rows search(AuthorizedSearch search, QueryBudget queries) {
    TypedSearchRequest request = search.request();
    DatasetProjection projection = projection(request.projection());
    Filters filters = filters(request.filters());

    queries.next();
    List<Integer> visible =
        visibleDatasetService.findVisibleDatasetIds(search, SearchView.DATASETS);
    queries.next();
    Map<Integer, DatasetRowClass> rowClasses =
        visibleDatasetService.findDatasetRowClasses(
            search, projection, visible, needsStudy(request.scope()));
    List<Integer> searched =
        typedSearchTextService.findMatchingDatasetIds(rowClasses, request.search(), queries);
    queries.next();
    List<Integer> matching =
        typedDatasetFilterService.findMatchingDatasetIds(
            searched, rowClasses, projection, filters.datasets(), 0, Integer.MAX_VALUE);
    if (!filters.assets().isEmpty()) {
      // Dataset filters first, as in the counts view: the datasets given decide a study's assets.
      queries.next();
      matching =
          assetFilterDAO.findDatasetIdsWithMatchingAssets(
              matching.stream().filter(id -> readsAssets(rowClasses.get(id))).toList(),
              filters.assets());
    }

    TypedSearchRequest.Page page = request.page();
    List<Map<String, Object>> results = List.of();
    if (page.limit() > 0 && page.offset() < matching.size()) {
      queries.next();
      List<Integer> pageIds = page(request.sort(), matching, rowClasses, page);
      queries.next();
      Map<Integer, String> documents = typedDatasetRowDAO.findDocuments(pageIds);
      results =
          pageIds.stream()
              .filter(documents::containsKey)
              .map(id -> row(documents.get(id), projection, rowClasses.get(id)))
              .toList();
    }

    Map<String, List<TypedSearchResponse.FacetBucket>> facets = Map.of();
    if (!request.facets().isEmpty()) {
      queries.next();
      facets =
          typedDatasetFilterService.countFacets(
              matching, rowClasses, projection, DatasetFilters.NONE, request.facets());
    }
    return new TypedSearchResponse.Rows(
        TypedSearchRequest.viewName(SearchView.DATASETS), matching.size(), page, results, facets);
  }

  private List<Integer> page(
      TypedSearchRequest.Sort sort,
      List<Integer> matching,
      Map<Integer, DatasetRowClass> rowClasses,
      TypedSearchRequest.Page page) {
    if (sort == null) {
      return typedDatasetRowDAO.findPage(
          matching, null, false, List.of(), page.offset(), page.limit());
    }
    if (!(sort.key() instanceof DatasetSearchKey key)) {
      throw new IllegalArgumentException("Not a sort key of datasets: " + sort.key().key());
    }
    return typedDatasetRowDAO.findPage(
        matching,
        key.key(),
        sort.descending(),
        matching.stream()
            .filter(id -> rowClasses.get(id).reads(key, SearchOperation.SORT))
            .toList(),
        page.offset(),
        page.limit());
  }

  /** The library, the owned-by-the-user and the study scopes return only datasets with a study. */
  private static boolean needsStudy(SearchScope scope) {
    return switch (scope) {
      case SearchScope.Library _, SearchScope.OwnedByMe _, SearchScope.Study _ -> true;
      case SearchScope.Dacs _, SearchScope.Datasets _, SearchScope.DatasetIdentifiers _ -> false;
    };
  }

  /** The dataset creator grant and the submitted DAR grant show no asset of the study. */
  private static boolean readsAssets(DatasetRowClass rowClass) {
    return Arrays.stream(AssetFilterKey.values())
        .allMatch(key -> rowClass.reads(key, SearchOperation.FILTER));
  }

  private static DatasetProjection projection(String name) {
    return Arrays.stream(DatasetProjection.values())
        .filter(projection -> projection.projectionName().equals(name))
        .findFirst()
        .orElseThrow(() -> new IllegalArgumentException("No dataset projection: " + name));
  }

  private static Map<String, Object> row(
      String document, DatasetProjection projection, DatasetRowClass rowClass) {
    JsonObject projected =
        DatasetRowProjector.project(
            JsonParser.parseString(document).getAsJsonObject(), projection, rowClass);
    Map<String, Object> row = new LinkedHashMap<>();
    for (Map.Entry<String, JsonElement> field : projected.entrySet()) {
      row.put(field.getKey(), field.getValue());
    }
    return row;
  }

  private record Filters(DatasetFilters datasets, List<AssetFilter> assets) {}

  /** The filters on the dataset keys, and those on the asset keys, which narrow the studies. */
  private static Filters filters(List<SearchFilter> searchFilters) {
    DatasetFilters.Builder datasets = DatasetFilters.builder();
    List<AssetFilter> assets = new ArrayList<>();
    for (SearchFilter filter : searchFilters) {
      switch (filter) {
        case SearchFilter.Text(DatasetSearchKey key, List<String> values) ->
            datasets.values(key, values);
        case SearchFilter.Flags(DatasetSearchKey key, List<Boolean> values) ->
            datasets.values(key, values);
        case SearchFilter.NumberRange(DatasetSearchKey key, var gte, var lte) ->
            datasets.range(key, gte, lte);
        case SearchFilter.Text(AssetFilterKey key, List<String> values) ->
            assets.add(new AssetFilter(key, values, null, null));
        case SearchFilter.NumberRange(AssetFilterKey key, var gte, var lte) ->
            assets.add(
                AssetFilter.range(
                    key,
                    gte == null ? null : gte.toPlainString(),
                    lte == null ? null : lte.toPlainString()));
        case SearchFilter.DateRange(AssetFilterKey key, var gte, var lte) ->
            assets.add(
                AssetFilter.range(
                    key, gte == null ? null : gte.toString(), lte == null ? null : lte.toString()));
        default ->
            throw new IllegalArgumentException("No dataset filter on key " + filter.key().key());
      }
    }
    return new Filters(datasets.build(), assets);
  }
}
