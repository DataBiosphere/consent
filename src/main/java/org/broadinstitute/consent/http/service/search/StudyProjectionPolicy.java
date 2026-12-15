package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.StudyProjection.HEADER;
import static org.broadinstitute.consent.http.service.search.StudyProjection.LIBRARY;
import static org.broadinstitute.consent.http.service.search.StudyProjection.SUBMISSION;

import java.util.List;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.DacLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Dacs;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Datasets;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.FullLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Library;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Scope;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Study;

/**
 * The scopes and projections of the {@code studies} view, and its sort rule:
 * docs/plans/typed-search-studies.md, sections 2, 4, and 5. The library projection leaves out the
 * custodian emails, so the library scope does not return the emails of each study in bulk.
 *
 * <p>The caller must call {@link #requireScope}, then authorize the scope, and then use the other
 * methods (typed search contract, section 9).
 */
public final class StudyProjectionPolicy {

  private StudyProjectionPolicy() {}

  /**
   * Checks that the view accepts the scope. The endpoint must call this before it authorizes the
   * scope: a scope that the view does not accept gets a 400, also for a user who cannot use it.
   *
   * @throws SearchFieldException for the DAC scope and the dataset scopes, which no caller sends
   *     for studies today
   * @throws IllegalArgumentException for a scope that no search request sends
   */
  public static void requireScope(Scope scope) {
    switch (scope) {
      case FullLibrary ignored -> {}
      case Library ignored -> {}
      case OwnedByCaller ignored -> {}
      case Study ignored -> {}
      case Dacs ignored -> throw SearchFieldException.scopeNotAccepted("studies", "dacIds");
      case Datasets ignored -> throw SearchFieldException.scopeNotAccepted("studies", "datasetIds");
      case DacLibrary ignored ->
          throw new IllegalArgumentException("No search request sends the DAC library scope");
    }
  }

  /**
   * The projection of the request, or the default of the scope when the request names none. The
   * endpoint must authorize the scope first.
   *
   * @param requested The {@code projection} of the request, or null
   * @throws SearchFieldException for a projection that the scope does not permit or that does not
   *     exist, and for a scope that {@link #requireScope} refuses
   */
  public static StudyProjection resolve(Scope scope, String requested) {
    requireScope(scope);
    String scopeName;
    // The default of the scope is first.
    List<StudyProjection> permitted;
    if (scope instanceof OwnedByCaller) {
      scopeName = "ownedByMe";
      permitted = List.of(SUBMISSION, LIBRARY);
    } else if (scope instanceof Study) {
      scopeName = "studyId";
      permitted = List.of(HEADER);
    } else {
      scopeName = "library";
      permitted = List.of(LIBRARY);
    }
    if (requested == null) {
      return permitted.getFirst();
    }
    return permitted.stream()
        .filter(projection -> projection.projectionName().equals(requested))
        .findFirst()
        .orElseThrow(() -> SearchFieldException.projectionNotPermitted(scopeName, requested));
  }

  /**
   * The sort key of the request, if the projection permits it. A sort by a personal data field
   * needs a projection that returns the field, because the order of the rows shows its values.
   *
   * @throws SearchFieldException for a key that is not a sort key of the view, or that the
   *     projection does not permit
   */
  public static SearchKey requireSort(String key, StudyProjection projection) {
    SearchKey found = SearchFieldRegistry.require(SearchView.STUDIES, SearchOperation.SORT, key);
    if (found instanceof StudySortKey sortKey
        && sortKey
            .personalField()
            .filter(field -> !projection.fields().contains(field))
            .isPresent()) {
      throw SearchFieldException.sortNotPermitted(projection.projectionName(), key);
    }
    return found;
  }
}
