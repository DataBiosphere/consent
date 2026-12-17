package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.db.AssetFacetDAO;
import org.broadinstitute.consent.http.db.AssetFilterDAO;
import org.broadinstitute.consent.http.db.TypedCountsDAO;
import org.broadinstitute.consent.http.db.TypedCountsDAO.StudyDatasetCounts;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.AssetFilterKey;
import org.broadinstitute.consent.http.service.search.CountsTotal;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetProjection;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.SearchAssetType;
import org.broadinstitute.consent.http.service.search.SearchOperation;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.FacetBucket;
import org.jdbi.v3.core.Jdbi;

/**
 * The totals of the {@code counts} view over the visible datasets of a request: each total equals
 * the {@code total} of its view for the same scope and filters (docs/plans/typed-search-counts.md,
 * section 2). It also counts the asset rows of each facet value of an {@code assets} request.
 *
 * <p>A study, and each asset row of it, counts if one of its datasets passes the dataset filters by
 * itself, its study passes the asset filters, and its row class shows the assets of the study. A
 * dataset that only its creator sees thus counts on the Datasets total and not on the others.
 */
public class TypedCountsService {

  // No row class of the library and owned scopes has fields that depend on the projection.
  private static final DatasetProjection PROJECTION = DatasetProjection.LIBRARY;

  private final AssetFacetDAO assetFacetDAO;
  private final AssetFilterDAO assetFilterDAO;
  private final TypedCountsDAO typedCountsDAO;
  private final TypedDatasetFilterService typedDatasetFilterService;

  @Inject
  public TypedCountsService(Jdbi jdbi, TypedDatasetFilterService typedDatasetFilterService) {
    this.assetFacetDAO = jdbi.onDemand(AssetFacetDAO.class);
    this.assetFilterDAO = jdbi.onDemand(AssetFilterDAO.class);
    this.typedCountsDAO = jdbi.onDemand(TypedCountsDAO.class);
    this.typedDatasetFilterService = typedDatasetFilterService;
  }

  /**
   * The ten totals, each present.
   *
   * @param studyViewIds The visible datasets under the rules of the {@code studies} view, which has
   *     no approved rule, for the studies and asset totals
   * @param datasetViewIds The visible datasets under the rules of the {@code datasets} view, which
   *     has the approved rule in the library scope, for the datasets total. A dataset that only its
   *     creator sees is in this set and not in the other.
   * @param rowClasses The class of each dataset of both sets. Both sets must already be narrowed by
   *     the search text of the request; this method applies no search.
   */
  public Map<CountsTotal, Long> countTotals(
      Collection<Integer> studyViewIds,
      Collection<Integer> datasetViewIds,
      Map<Integer, DatasetRowClass> rowClasses,
      DatasetFilters datasetFilters,
      List<AssetFilter> assetFilters) {
    List<Integer> withAssets =
        withAssets(matching(studyViewIds, rowClasses, datasetFilters), rowClasses);
    StudyDatasetCounts studyDatasetCounts =
        typedCountsDAO.countStudiesAndDatasets(
            passing(withAssets, rowClasses, assetFilters),
            passing(
                matching(datasetViewIds, rowClasses, datasetFilters), rowClasses, assetFilters));

    Map<CountsTotal, Long> totals = new EnumMap<>(CountsTotal.class);
    totals.put(CountsTotal.STUDIES, studyDatasetCounts.studies());
    totals.put(CountsTotal.DATASETS, studyDatasetCounts.datasets());
    Map<SearchAssetType, Long> assetRows = typedCountsDAO.countAssetRows(withAssets, assetFilters);
    for (CountsTotal total : CountsTotal.values()) {
      total.assetType().ifPresent(type -> totals.put(total, assetRows.get(type)));
    }
    return totals;
  }

  /**
   * The facets of an {@code assets} request: the option corpus of a tab. The caller leaves out the
   * filters on the facet keys of the tab (typed search contract, section 2).
   *
   * @param datasetIds The visible datasets under the rules of the {@code assets} view, already
   *     narrowed by the search text of the request; this method applies no search
   * @param rowClasses The class of each visible row
   * @return The buckets of each facet, in the order of the request
   */
  public Map<String, List<FacetBucket>> countAssetFacets(
      Collection<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      DatasetFilters datasetFilters,
      SearchAssetType assetType,
      List<AssetFilter> assetFilters,
      List<TypedSearchRequest.Facet> facets) {
    return assetFacetDAO.findAssetFacets(
        withAssets(matching(datasetIds, rowClasses, datasetFilters), rowClasses),
        assetType,
        assetFilters,
        facets);
  }

  private List<Integer> matching(
      Collection<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      DatasetFilters datasetFilters) {
    return typedDatasetFilterService.findMatchingDatasetIds(
        datasetIds, rowClasses, PROJECTION, datasetFilters, 0, Integer.MAX_VALUE);
  }

  /** The datasets whose study passes the asset filters; a row that hides assets passes none. */
  private List<Integer> passing(
      List<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      List<AssetFilter> assetFilters) {
    return assetFilters.isEmpty()
        ? datasetIds
        : assetFilterDAO.findDatasetIdsWithMatchingAssets(
            withAssets(datasetIds, rowClasses), assetFilters);
  }

  private static List<Integer> withAssets(
      List<Integer> datasetIds, Map<Integer, DatasetRowClass> rowClasses) {
    return datasetIds.stream().filter(id -> showsAssets(rowClasses.get(id))).toList();
  }

  /** The dataset creator grant and the submitted DAR grant show no asset of the study. */
  private static boolean showsAssets(DatasetRowClass rowClass) {
    return Arrays.stream(AssetFilterKey.values())
        .allMatch(key -> rowClass.reads(key, SearchOperation.FILTER));
  }
}
