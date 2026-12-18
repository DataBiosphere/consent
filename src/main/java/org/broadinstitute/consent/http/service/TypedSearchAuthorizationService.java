package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.SearchScope;
import org.broadinstitute.consent.http.service.search.SearchView;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;

/**
 * Checks that the caller may search the targets of a typed search request. A target that the caller
 * cannot see gives the same 404 as a target that does not exist, and one such target refuses the
 * whole request. The two dataset scopes pass only when each dataset is visible under the rules of
 * the request.
 */
public class TypedSearchAuthorizationService {

  private final VisibleDatasetService visibleDatasetService;

  @Inject
  public TypedSearchAuthorizationService(VisibleDatasetService visibleDatasetService) {
    this.visibleDatasetService = visibleDatasetService;
  }

  /**
   * @throws TypedSearchException with 404 for a target that the caller cannot see
   */
  public AuthorizedSearch authorize(TypedSearchRequest request, SearchCaller caller) {
    return authorize(request, caller, () -> {});
  }

  /**
   * @param beforeEachQuery Runs before each query of the check, to spend the time budget
   * @throws TypedSearchException with 404 for a target that the caller cannot see
   */
  public AuthorizedSearch authorize(
      TypedSearchRequest request, SearchCaller caller, Runnable beforeEachQuery) {
    SearchScope scope = request.scope();
    switch (scope) {
      case SearchScope.Library ignored -> {}
      case SearchScope.OwnedByMe ignored -> {}
      case SearchScope.Dacs dacs -> {
        if (!caller.roles().contains(UserRoles.ADMIN)
            && !caller.dacIds().containsAll(dacs.dacIds())) {
          throw TypedSearchException.notFound(scope.scopeName());
        }
      }
      case SearchScope.Study study -> {
        boolean datasetCreatorGrant = request.view() == SearchView.DATASETS;
        beforeEachQuery.run();
        if (!visibleDatasetService.isStudyVisible(caller, study.studyId(), datasetCreatorGrant)) {
          throw TypedSearchException.notFound(scope.scopeName());
        }
      }
      case SearchScope.Datasets datasets -> {
        return authorizeDatasets(
            request, caller, Set.copyOf(datasets.datasetIds()), beforeEachQuery);
      }
      case SearchScope.DatasetIdentifiers identifiers -> {
        beforeEachQuery.run();
        Map<String, Integer> idsByIdentifier =
            visibleDatasetService.findDatasetIdsByIdentifier(identifiers.identifiers());
        // The visibility query runs for a missing identifier too: a faster 404 would show that a
        // hidden dataset exists.
        AuthorizedSearch search =
            authorizeDatasets(
                request, caller, Set.copyOf(idsByIdentifier.values()), beforeEachQuery);
        if (!idsByIdentifier.keySet().containsAll(identifiers.identifiers())) {
          throw TypedSearchException.notFound(scope.scopeName());
        }
        return search;
      }
    }
    return new AuthorizedSearch(request, caller, Set.of());
  }

  /** Every dataset must be visible to the caller under the rules of the request. */
  private AuthorizedSearch authorizeDatasets(
      TypedSearchRequest request,
      SearchCaller caller,
      Set<Integer> datasetIds,
      Runnable beforeEachQuery) {
    AuthorizedSearch search = new AuthorizedSearch(request, caller, datasetIds);
    beforeEachQuery.run();
    List<Integer> visible =
        visibleDatasetService.findVisibleDatasetIds(search, SearchView.DATASETS);
    if (!Set.copyOf(visible).containsAll(datasetIds)) {
      throw TypedSearchException.notFound(request.scope().scopeName());
    }
    return search;
  }
}
