package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.DatasetProjection.DAC_TABLE;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.DATA_USE;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.DETAIL;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.LIBRARY;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.SELECTION;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.SUBMISSION;

import java.util.Collections;
import java.util.List;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;

/**
 * The projections that each scope of the {@code datasets} view permits:
 * docs/plans/typed-search-datasets-registry.md, section 5. The rule keeps names and email addresses
 * in the responses of the pages that show them today.
 *
 * <p>The caller must authorize the scope first (typed search contract, section 9). This rule does
 * not check that the user can use the scope or read its targets.
 */
public final class DatasetProjectionPolicy {

  private DatasetProjectionPolicy() {}

  /**
   * The projection of the request, or the default of the scope when the request names none.
   *
   * @param scope The scope of the request. The one-id rule of {@code detail} counts the ids or
   *     identifiers as the caller sent them, repeats included.
   * @param requested The {@code projection} of the request, or null
   * @throws SearchFieldException for a projection that the scope does not permit to the caller, or
   *     that does not exist. The two cases get the same message, except for {@code dacTable} in the
   *     DAC scope, which names the role for a caller who is neither a Chairperson nor an Admin.
   */
  public static DatasetProjection resolve(
      SearchCaller caller, SearchScope scope, String requested) {
    List<DatasetProjection> permitted = permitted(caller, scope);
    if (requested == null) {
      return permitted.getFirst();
    }
    if (scope instanceof SearchScope.Dacs
        && DAC_TABLE.projectionName().equals(requested)
        && !caller.roles().contains(UserRoles.ADMIN)
        && !caller.roles().contains(UserRoles.CHAIRPERSON)) {
      throw SearchFieldException.projectionNotPermittedForRole(requested);
    }
    return permitted.stream()
        .filter(projection -> projection.projectionName().equals(requested))
        .findFirst()
        .orElseThrow(
            () -> SearchFieldException.projectionNotPermitted(scope.scopeName(), requested));
  }

  /** The projections of the scope, with the default first. */
  private static List<DatasetProjection> permitted(SearchCaller caller, SearchScope scope) {
    return switch (scope) {
      case SearchScope.Library _ -> List.of(LIBRARY);
      case SearchScope.OwnedByMe _ -> List.of(SUBMISSION, LIBRARY);
      case SearchScope.Study _ -> List.of(LIBRARY, SELECTION);
      case SearchScope.Datasets datasets -> datasetPage(datasets.datasetIds().size());
      case SearchScope.DatasetIdentifiers identifiers ->
          datasetPage(identifiers.identifiers().size());
      // Only a Chairperson can open the DAC Datasets page. A Member reads the data use fields.
      case SearchScope.Dacs dacs ->
          caller.roles().contains(UserRoles.ADMIN)
                  || !Collections.disjoint(caller.chairDacIds(), dacs.dacIds())
              ? List.of(DAC_TABLE, DATA_USE)
              : List.of(DATA_USE);
    };
  }

  /** The dataset page reads one dataset. A list of two or more cannot read its fields. */
  private static List<DatasetProjection> datasetPage(int targets) {
    return targets == 1 ? List.of(DATA_USE, DETAIL) : List.of(DATA_USE);
  }
}
