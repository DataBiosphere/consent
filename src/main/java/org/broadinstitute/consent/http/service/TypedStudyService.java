package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.db.AssetFilterDAO;
import org.broadinstitute.consent.http.db.TypedDatasetFilterDAO;
import org.broadinstitute.consent.http.db.TypedDatasetFilterQuery;
import org.broadinstitute.consent.http.db.TypedStudyDAO;
import org.broadinstitute.consent.http.db.TypedStudyDAO.StudyRow;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.StudyProjection;
import org.broadinstitute.consent.http.service.search.StudySortKey;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.jdbi.v3.core.Jdbi;

/**
 * The study rows of the {@code studies} view: the visible datasets that match the filters on the
 * dataset keys, of the studies that pass the asset filters, grouped by study
 * (docs/plans/typed-search-studies.md, section 2). A page and its total come from the same filters
 * over the same datasets.
 *
 * <p>Only a full row counts in a study row. A study row returns the fields of its study, which the
 * dataset creator grant does not show (section 4), and the personal fields that a DAC Member row
 * withholds; the submitted DAR grant applies only to the dataset scopes.
 */
public class TypedStudyService {

  private final AssetFilterDAO assetFilterDAO;
  private final TypedDatasetFilterDAO typedDatasetFilterDAO;
  private final TypedStudyDAO typedStudyDAO;

  @Inject
  public TypedStudyService(Jdbi jdbi) {
    this.assetFilterDAO = jdbi.onDemand(AssetFilterDAO.class);
    this.typedDatasetFilterDAO = jdbi.onDemand(TypedDatasetFilterDAO.class);
    this.typedStudyDAO = jdbi.onDemand(TypedStudyDAO.class);
  }

  /**
   * One page of the study rows.
   *
   * @param datasetIds The visible datasets, from {@link VisibleDatasetService}
   * @param rowClasses The class of each visible row, {@code FULL} included. A missing class is an
   *     error, so that a limited row is never read as a full one.
   * @param assetFilters The filters on the asset keys, each a study filter
   * @param sort The sort of the request, or null for study id order
   */
  public List<StudyRow> findStudyRows(
      Collection<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      DatasetFilters filters,
      List<AssetFilter> assetFilters,
      TypedSearchRequest.Sort sort,
      long offset,
      int limit) {
    if (offset < 0 || limit < 0) {
      throw new IllegalArgumentException("A page needs an offset and a limit of 0 or more");
    }
    StudySortKey sortKey = null;
    if (sort != null) {
      if (!(sort.key() instanceof StudySortKey key)) {
        throw new IllegalArgumentException("Not a sort key of studies: " + sort.key().key());
      }
      sortKey = key;
    }
    return typedStudyDAO.findStudyRows(
        query(datasetIds, rowClasses, filters, assetFilters),
        sortKey,
        sort != null && sort.descending(),
        offset,
        limit);
  }

  public long countStudies(
      Collection<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      DatasetFilters filters,
      List<AssetFilter> assetFilters) {
    return typedStudyDAO.countStudies(query(datasetIds, rowClasses, filters, assetFilters));
  }

  /**
   * The fields of the projection, in its order. A field without a value is absent: no null, and no
   * empty list (typed search contract, section 7).
   */
  public static Map<String, Object> project(StudyRow row, StudyProjection projection) {
    Map<String, Object> fields = new LinkedHashMap<>();
    for (String field : projection.fields()) {
      Object value = value(row, field);
      if (value != null && !(value instanceof List<?> list && list.isEmpty())) {
        fields.put(field, value);
      }
    }
    return fields;
  }

  private static Object value(StudyRow row, String field) {
    return switch (field) {
      case "studyId" -> row.studyId();
      case "studyName" -> row.studyName();
      case "studyDescription" -> row.studyDescription();
      case "piName" -> row.piName();
      case "species" -> row.species();
      case "phenotype" -> row.phenotype();
      case "dataTypes" -> row.dataTypes();
      case "dataCustodianEmail" -> row.dataCustodianEmail();
      case "dataUseCodes" -> row.dataUseCodes();
      case "accessTypes" -> row.accessTypes();
      case "datasetCount" -> row.datasetCount();
      case "totalParticipants" -> row.totalParticipants();
      case "datasetIds" -> row.datasetIds();
      case "modelCount" -> row.modelCount();
      case "workspaceCount" -> row.workspaceCount();
      default -> throw new IllegalArgumentException("No study row field: " + field);
    };
  }

  private TypedDatasetFilterQuery query(
      Collection<Integer> datasetIds,
      Map<Integer, DatasetRowClass> rowClasses,
      DatasetFilters filters,
      List<AssetFilter> assetFilters) {
    List<Integer> full =
        datasetIds.stream().filter(id -> rowClass(rowClasses, id) == DatasetRowClass.FULL).toList();
    TypedDatasetFilterQuery matching = TypedDatasetFilterService.query(full, filters);
    if (assetFilters.isEmpty()) {
      return matching;
    }
    // Dataset filters first, as in the Studies total: the datasets given decide a study's assets.
    return TypedDatasetFilterService.query(
        assetFilterDAO.findDatasetIdsWithMatchingAssets(
            typedDatasetFilterDAO.findMatchingDatasetIds(matching, 0, Integer.MAX_VALUE),
            assetFilters),
        DatasetFilters.NONE);
  }

  private static DatasetRowClass rowClass(Map<Integer, DatasetRowClass> rowClasses, Integer id) {
    DatasetRowClass rowClass = rowClasses.get(id);
    if (rowClass == null) {
      throw new IllegalArgumentException("No row class for dataset " + id);
    }
    return rowClass;
  }
}
