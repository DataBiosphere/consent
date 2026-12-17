package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.broadinstitute.consent.http.db.TypedDatasetFacetQuery;
import org.broadinstitute.consent.http.db.TypedDatasetFilterDAO;
import org.broadinstitute.consent.http.db.TypedDatasetFilterQuery;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetProjection;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.broadinstitute.consent.http.service.search.SearchOperation;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.FacetBucket;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Jdbi;

/**
 * Narrows the visible datasets of a request by its filters on the dataset keys. A page, its total
 * and its facets come from the same filters over the same datasets.
 *
 * <p>A row whose fields a grant limits matches no filter on a key that its class does not read
 * (docs/plans/typed-search-datasets-registry.md, section 3, "Rows with limited fields"), and a row
 * the projection cannot read is left out, as for a dataset that does not exist.
 */
public class TypedDatasetFilterService {

  private final TypedDatasetFilterDAO typedDatasetFilterDAO;

  @Inject
  public TypedDatasetFilterService(Jdbi jdbi) {
    this.typedDatasetFilterDAO = jdbi.onDemand(TypedDatasetFilterDAO.class);
  }

  /**
   * One page of the matching datasets, in id order.
   *
   * @param datasetIds The visible datasets, from {@link VisibleDatasetService}
   * @param rowClasses The class of each visible row, {@code FULL} included. A missing class is an
   *     error, so that a limited row is never read as a full one.
   * @param projection The projection of the request, which decides whether a limited row is read
   */
  public List<Integer> findMatchingDatasetIds(
      Collection<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      DatasetProjection projection,
      DatasetFilters filters,
      long offset,
      int limit) {
    if (offset < 0 || limit < 0) {
      throw new IllegalArgumentException("A page needs an offset and a limit of 0 or more");
    }
    return typedDatasetFilterDAO.findMatchingDatasetIds(
        query(datasetIds, rowClasses, projection, filters), offset, limit);
  }

  public long countMatchingDatasets(
      Collection<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      DatasetProjection projection,
      DatasetFilters filters) {
    return typedDatasetFilterDAO.countMatchingDatasets(
        query(datasetIds, rowClasses, projection, filters));
  }

  /**
   * The buckets of each requested facet over the datasets that the filters match, so a facet counts
   * the rows of the total. Each filter applies, a filter on the key of the facet too. A row whose
   * class does not read the key of a facet is in none of its buckets, and still in the total.
   *
   * @param facets The facets of the request, each on a dataset key that permits a facet
   * @return One entry for each facet, by key, in the order of the request. A facet without values
   *     has no buckets.
   */
  public Map<String, List<FacetBucket>> countFacets(
      Collection<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      DatasetProjection projection,
      DatasetFilters filters,
      List<TypedSearchRequest.Facet> facets) {
    Map<DatasetSearchKey, Integer> sizes = sizes(facets);
    if (sizes.isEmpty()) {
      return Map.of();
    }
    TypedDatasetFilterQuery query = query(datasetIds, rowClasses, projection, filters);
    List<Integer> matchable = query.datasetIds();
    Map<String, List<FacetBucket>> buckets = new LinkedHashMap<>();
    facets.forEach(facet -> buckets.put(facet.key().key(), new ArrayList<>()));
    typedDatasetFilterDAO
        .countFacets(
            query,
            new TypedDatasetFacetQuery(
                readers(matchable, rowClasses, sizes, DatasetSearchKey.ACCESS_MANAGEMENT),
                sizes.getOrDefault(DatasetSearchKey.ACCESS_MANAGEMENT, 0),
                readers(matchable, rowClasses, sizes, DatasetSearchKey.DATA_USE),
                sizes.getOrDefault(DatasetSearchKey.DATA_USE, 0),
                readers(matchable, rowClasses, sizes, DatasetSearchKey.DATA_USE_MODIFIERS),
                sizes.getOrDefault(DatasetSearchKey.DATA_USE_MODIFIERS, 0),
                readers(matchable, rowClasses, sizes, DatasetSearchKey.DATA_TYPE),
                sizes.getOrDefault(DatasetSearchKey.DATA_TYPE, 0),
                readers(matchable, rowClasses, sizes, DatasetSearchKey.DAC),
                sizes.getOrDefault(DatasetSearchKey.DAC, 0)))
        .forEach(
            bucket ->
                buckets
                    .get(bucket.facetKey())
                    .add(new FacetBucket(bucket.value(), bucket.count())));
    Map<String, List<FacetBucket>> result = new LinkedHashMap<>();
    buckets.forEach((key, values) -> result.put(key, List.copyOf(values)));
    return Collections.unmodifiableMap(result);
  }

  public static TypedDatasetFilterQuery query(
      Collection<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      DatasetProjection projection,
      DatasetFilters filters) {
    Set<DatasetSearchKey> keys = filters.keys();
    // Filters combine with AND, so a row that one of them cannot read matches none.
    return query(
        datasetIds.stream()
            .filter(id -> reads(rowClass(rowClasses, id), projection, keys))
            .toList(),
        filters);
  }

  /**
   * The query over datasets that each read every filter key, such as the full rows of a study.
   *
   * @param readableIds The datasets the filters narrow, with no row that a filter cannot read
   */
  public static TypedDatasetFilterQuery query(List<Integer> readableIds, DatasetFilters filters) {
    return new TypedDatasetFilterQuery(
        readableIds,
        filters.accessManagement() != null,
        listOf(filters.accessManagement()),
        json(filters.dataUse()),
        json(filters.dataUseModifiers()),
        json(filters.dataType()),
        json(filters.dac()),
        filters.participantCount() == null ? null : filters.participantCount().gte(),
        filters.participantCount() == null ? null : filters.participantCount().lte(),
        filters.soApprovalModel() != null,
        listOf(filters.soApprovalModel()),
        filters.instantApproval() != null,
        listOf(filters.instantApproval()));
  }

  private static Map<DatasetSearchKey, Integer> sizes(List<TypedSearchRequest.Facet> facets) {
    Map<DatasetSearchKey, Integer> sizes = new EnumMap<>(DatasetSearchKey.class);
    for (TypedSearchRequest.Facet facet : facets) {
      if (!(facet.key() instanceof DatasetSearchKey key)
          || !key.operations().contains(SearchOperation.FACET)) {
        throw new IllegalArgumentException("No dataset facet on key " + facet.key().key());
      }
      if (facet.size() < 1) {
        throw new IllegalArgumentException("A facet needs a size of 1 or more: " + key.key());
      }
      if (sizes.put(key, facet.size()) != null) {
        throw new IllegalArgumentException("A facet key is repeated: " + key.key());
      }
    }
    return sizes;
  }

  private static List<Integer> readers(
      List<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      Map<DatasetSearchKey, Integer> sizes,
      DatasetSearchKey key) {
    if (!sizes.containsKey(key)) {
      return List.of();
    }
    return datasetIds.stream()
        .filter(id -> rowClasses.get(id).reads(key, SearchOperation.FACET))
        .toList();
  }

  private static DatasetRowClass rowClass(Map<Integer, DatasetRowClass> rowClasses, Integer id) {
    DatasetRowClass rowClass = rowClasses.get(id);
    if (rowClass == null) {
      throw new IllegalArgumentException("No row class for dataset " + id);
    }
    return rowClass;
  }

  private static boolean reads(
      DatasetRowClass rowClass, DatasetProjection projection, Set<DatasetSearchKey> keys) {
    return !rowClass.returnedFields(projection).isEmpty()
        && keys.stream().allMatch(key -> rowClass.reads(key, SearchOperation.FILTER));
  }

  private static <T> List<T> listOf(Set<T> values) {
    return values == null ? List.of() : List.copyOf(values);
  }

  private static String json(List<Set<String>> filters) {
    return GsonUtil.getInstance().toJson(filters);
  }
}
