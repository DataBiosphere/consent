package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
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
 * whole request.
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
        if (!visibleDatasetService.isStudyVisible(caller, study.studyId(), datasetCreatorGrant)) {
          throw TypedSearchException.notFound(scope.scopeName());
        }
      }
      // The dataset targets are not checked yet, so they stay closed.
      case SearchScope.Datasets ignored -> throw TypedSearchException.notFound(scope.scopeName());
      case SearchScope.DatasetIdentifiers ignored ->
          throw TypedSearchException.notFound(scope.scopeName());
    }
    return new AuthorizedSearch(request, caller, Set.of());
  }
}
