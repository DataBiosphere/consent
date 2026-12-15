package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.db.TypedDatasetFilterDAO;
import org.broadinstitute.consent.http.db.TypedDatasetFilterQuery;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Jdbi;

/**
 * Narrows the visible datasets of a request by its filters on the dataset keys. A page and its
 * total come from the same filters over the same datasets.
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
   */
  public List<Integer> findMatchingDatasetIds(
      Collection<Integer> datasetIds, DatasetFilters filters, int offset, int limit) {
    return typedDatasetFilterDAO.findMatchingDatasetIds(query(datasetIds, filters), offset, limit);
  }

  public long countMatchingDatasets(Collection<Integer> datasetIds, DatasetFilters filters) {
    return typedDatasetFilterDAO.countMatchingDatasets(query(datasetIds, filters));
  }

  public static TypedDatasetFilterQuery query(
      Collection<Integer> datasetIds, DatasetFilters filters) {
    return new TypedDatasetFilterQuery(
        List.copyOf(datasetIds),
        filters.accessManagement() != null,
        listOf(filters.accessManagement()),
        json(filters.dataUse()),
        json(filters.dataUseModifiers()),
        json(filters.dataType()),
        filters.dac() != null,
        listOf(filters.dac()),
        filters.participantCount() == null ? null : filters.participantCount().gte(),
        filters.participantCount() == null ? null : filters.participantCount().lte(),
        filters.soApprovalModel() != null,
        listOf(filters.soApprovalModel()),
        filters.instantApproval() != null,
        listOf(filters.instantApproval()));
  }

  private static <T> List<T> listOf(Set<T> values) {
    return values == null ? List.of() : List.copyOf(values);
  }

  private static String json(List<Set<String>> filters) {
    return GsonUtil.getInstance().toJson(filters);
  }
}
