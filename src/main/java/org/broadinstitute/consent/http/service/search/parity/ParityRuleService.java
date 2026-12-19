package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Inject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.broadinstitute.consent.http.db.DashboardSearchCountDAO;
import org.broadinstitute.consent.http.db.ParityRuleDAO;
import org.broadinstitute.consent.http.db.ParityRuleDAO.StudyDataset;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Datasets;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.broadinstitute.consent.http.service.VisibleDatasetService;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.AssetFilterConditions;
import org.broadinstitute.consent.http.service.search.AssetFilterKey;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.DatasetProjection;
import org.broadinstitute.consent.http.service.search.DatasetProjectionPolicy;
import org.broadinstitute.consent.http.service.search.SearchFilterMatch;
import org.broadinstitute.consent.http.service.search.SearchScope;
import org.broadinstitute.consent.http.service.search.SearchView;
import org.broadinstitute.consent.http.service.search.TypedSearchLimits;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchRequestParser;
import org.jdbi.v3.core.Jdbi;

/**
 * The data of the rule checks, from the database. The grants come from the visibility rules of
 * {@link VisibleDatasetService}; {@link ParityRuleDAO} reads the rest.
 */
public class ParityRuleService implements RuleContext {

  /** The public rule, under the grants of a study owner, a dataset creator and a submitted DAR. */
  private static final boolean PUBLIC_RULE = true;

  /** The datasets of My Data Submissions, as PostgresDashboardSearchService reads them. */
  private static final VisibleDatasetRules OWNED =
      new VisibleDatasetRules(false, false, false, false, new OwnedByCaller());

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** Reads a typed request as the typed search does, so that its rules come from the same code. */
  private static final TypedSearchRequestParser PARSER =
      new TypedSearchRequestParser(TypedSearchLimits.DEFAULT);

  private final ParityRuleDAO parityRuleDAO;
  private final DashboardSearchCountDAO dashboardSearchCountDAO;
  private final VisibleDatasetService visibleDatasetService;

  @Inject
  public ParityRuleService(Jdbi jdbi, VisibleDatasetService visibleDatasetService) {
    this.parityRuleDAO = jdbi.onDemand(ParityRuleDAO.class);
    this.dashboardSearchCountDAO = jdbi.onDemand(DashboardSearchCountDAO.class);
    this.visibleDatasetService = visibleDatasetService;
  }

  @Override
  public Set<Integer> nonPublicStudiesWithGrant(SearchCaller c, Collection<Integer> datasetIds) {
    if (datasetIds.isEmpty()) {
      return Set.of();
    }
    // Without roles and DACs, a dataset of a study that is not public is visible only by a grant.
    SearchCaller withoutRoles =
        new SearchCaller(c.userId(), c.email(), Set.of(), Set.of(), Set.of(), c.institutionId());
    Set<Integer> visible =
        new HashSet<>(
            visibleDatasetService.findVisibleDatasetIds(
                withoutRoles,
                new VisibleDatasetRules(
                    PUBLIC_RULE, false, true, false, new Datasets(Set.copyOf(datasetIds)))));
    visible.retainAll(parityRuleDAO.findDatasetIdsOfNonPublicStudies(List.copyOf(datasetIds)));
    return visible;
  }

  /**
   * The rules come from {@link AuthorizedSearch#rulesFor} and the finder from {@link
   * VisibleDatasetService#findVisibleDatasetIds(AuthorizedSearch, SearchView)}, for a caller
   * without roles and DACs. The {@code counts} view has more than one row view, so it gives no
   * dataset.
   */
  @Override
  public Set<Integer> nonPublicStudiesWithGrant(
      SearchCaller c, JsonNode typed, Collection<Integer> datasetIds) {
    if (datasetIds.isEmpty()) {
      return Set.of();
    }
    SearchCaller withoutRoles =
        new SearchCaller(c.userId(), c.email(), Set.of(), Set.of(), Set.of(), c.institutionId());
    TypedSearchRequest request;
    try {
      request = PARSER.parse(MAPPER.writeValueAsBytes(typed), withoutRoles);
    } catch (JsonProcessingException | RuntimeException e) {
      return Set.of();
    }
    if (request.view() == SearchView.COUNTS) {
      return Set.of();
    }
    Set<Integer> targets = new HashSet<>();
    if (request.scope() instanceof SearchScope.Datasets datasets) {
      targets.addAll(datasets.datasetIds());
    } else if (request.scope() instanceof SearchScope.DatasetIdentifiers identifiers) {
      targets.addAll(
          visibleDatasetService.findDatasetIdsByIdentifier(identifiers.identifiers()).values());
    }
    Set<Integer> visible =
        new HashSet<>(
            visibleDatasetService.findVisibleDatasetIds(
                new AuthorizedSearch(request, withoutRoles, targets), request.view()));
    visible.retainAll(datasetIds);
    visible.retainAll(parityRuleDAO.findDatasetIdsOfNonPublicStudies(List.copyOf(visible)));
    return visible;
  }

  @Override
  public Set<Integer> datasetsOfCustodianOrCreator(SearchCaller c, Collection<Integer> datasetIds) {
    Set<Integer> owned = new HashSet<>(visibleDatasetService.findVisibleDatasetIds(c, OWNED));
    owned.retainAll(datasetIds);
    return owned;
  }

  @Override
  public boolean isNonPublicWithoutGrant(
      SearchCaller c, String view, String projection, JsonNode scope) {
    if (scope.hasNonNull("studyId")) {
      int studyId = scope.get("studyId").asInt();
      return parityRuleDAO.isStudyNonPublic(studyId)
          && !visibleDatasetService.isStudyVisible(c, studyId, "datasets".equals(view));
    }
    Set<Integer> targets = new HashSet<>();
    SearchScope searchScope;
    if (scope.path("datasetIds").isArray()) {
      scope.get("datasetIds").forEach(id -> targets.add(id.asInt()));
      searchScope = new SearchScope.Datasets(List.copyOf(targets));
    } else if (scope.path("datasetIdentifiers").isArray()) {
      List<String> identifiers = new ArrayList<>();
      scope.get("datasetIdentifiers").forEach(id -> identifiers.add(id.asText()));
      Map<String, Integer> ids = visibleDatasetService.findDatasetIdsByIdentifier(identifiers);
      if (!ids.keySet().containsAll(identifiers)) {
        return false;
      }
      targets.addAll(ids.values());
      searchScope = new SearchScope.DatasetIdentifiers(identifiers);
    } else {
      return false;
    }
    if (targets.isEmpty()) {
      return false;
    }
    // Without a projection the typed search takes the default of the scope, which for a dataset
    // scope is dataUse.
    String resolved =
        projection != null || !"datasets".equals(view)
            ? projection
            : DatasetProjectionPolicy.resolve(c, searchScope, null).projectionName();
    // The grants of the dataset scope, as AuthorizedSearch.rulesFor applies them: the target is
    // hidden only when none applies.
    boolean submittedDarGrant =
        "datasets".equals(view) && DatasetProjection.DATA_USE.projectionName().equals(resolved);
    Set<Integer> hidden = new HashSet<>(targets);
    visibleDatasetService
        .findVisibleDatasetIds(
            c,
            new VisibleDatasetRules(
                PUBLIC_RULE, true, submittedDarGrant, false, new Datasets(targets)))
        .forEach(hidden::remove);
    return !hidden.isEmpty()
        && parityRuleDAO.findDatasetIdsOfNonPublicStudies(List.copyOf(hidden)).containsAll(hidden);
  }

  @Override
  public Set<Integer> datasetsMatchingOnlyAsWords(
      String key, List<String> values, Collection<Integer> datasetIds) {
    if (values.isEmpty() || datasetIds.isEmpty()) {
      return Set.of();
    }
    return Set.copyOf(
        parityRuleDAO.findDatasetIdsMatchingOnlyAsWords(
            key, List.copyOf(values), List.copyOf(datasetIds)));
  }

  @Override
  public Set<Integer> datasetsMatchingAssetValuePartly(
      JsonNode filter, Collection<Integer> datasetIds) {
    Optional<AssetFilterKey> key =
        Arrays.stream(AssetFilterKey.values())
            .filter(k -> k.key().equals(filter.path("key").asText()))
            .filter(k -> k.filterMatch().orElse(null) == SearchFilterMatch.CONTAINS)
            .findFirst();
    if (key.isEmpty() || !filter.path("values").isArray() || datasetIds.isEmpty()) {
      return Set.of();
    }
    List<String> values = new ArrayList<>();
    filter.get("values").forEach(v -> values.add(v.asText()));
    String condition =
        AssetFilterConditions.studyFilters(
                List.of(AssetFilter.values(key.get(), values.toArray(String[]::new))))
            .json();
    return Set.copyOf(
        parityRuleDAO.findDatasetIdsWithPartialAssetValue(condition, List.copyOf(datasetIds)));
  }

  @Override
  public long submissionTotalOnlyAsCustodian(SearchCaller c) {
    List<Integer> owned = visibleDatasetService.findVisibleDatasetIds(c, OWNED);
    if (owned.isEmpty()) {
      return 0;
    }
    List<Integer> created = parityRuleDAO.findDatasetIdsCreatedBy(c.userId(), owned);
    if (created.size() == owned.size()) {
      return 0;
    }
    return submissionTotal(owned) - submissionTotal(created);
  }

  /** As PostgresDashboardSearchService.getDataSubmissionCount: its rules have no public rule. */
  private long submissionTotal(List<Integer> datasetIds) {
    return dashboardSearchCountDAO.countDatasets(datasetIds, datasetIds).submissionTotal();
  }

  @Override
  public Map<Integer, Set<Integer>> publishedDatasetsOfStudies(Collection<Integer> studyIds) {
    Map<Integer, Set<Integer>> result = new LinkedHashMap<>();
    studyIds.forEach(id -> result.put(id, new HashSet<>()));
    if (!studyIds.isEmpty()) {
      for (StudyDataset row : parityRuleDAO.findPublishedDatasetsOfStudies(List.copyOf(studyIds))) {
        result.get(row.studyId()).add(row.datasetId());
      }
    }
    return result;
  }
}
