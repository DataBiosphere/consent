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
import org.broadinstitute.consent.http.models.VisibleDatasetRules.DacLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Dacs;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Datasets;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.FullLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Library;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Scope;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Study;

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
   * @param scope The scope of the request. A set of dataset ids has no duplicates, so the request
   *     parser must apply the one-id rule of {@code detail} to the list that the caller sent.
   * @param requested The {@code projection} of the request, or null
   * @throws SearchFieldException for a projection that the scope does not permit to the caller, or
   *     that does not exist. The two cases get the same message.
   * @throws IllegalArgumentException for a scope that no search request sends
   */
  public static DatasetProjection resolve(SearchCaller caller, Scope scope, String requested) {
    Permitted permitted = permitted(caller, scope);
    if (requested == null) {
      return permitted.projections().getFirst();
    }
    return permitted.projections().stream()
        .filter(projection -> projection.projectionName().equals(requested))
        .findFirst()
        .orElseThrow(
            () -> SearchFieldException.projectionNotPermitted(permitted.scopeName(), requested));
  }

  /** The scope name for a message, and its projections with the default first. */
  private record Permitted(String scopeName, List<DatasetProjection> projections) {}

  private static Permitted permitted(SearchCaller caller, Scope scope) {
    return switch (scope) {
      case FullLibrary ignored -> new Permitted("library", List.of(LIBRARY));
      case Library ignored -> new Permitted("library", List.of(LIBRARY));
      case OwnedByCaller ignored -> new Permitted("ownedByMe", List.of(SUBMISSION, LIBRARY));
      case Study ignored -> new Permitted("studyId", List.of(LIBRARY, SELECTION));
      // The dataset page reads one dataset. A list of two or more ids cannot read its fields.
      case Datasets datasets ->
          new Permitted(
              "datasetIds",
              datasets.datasetIds().size() == 1 ? List.of(DATA_USE, DETAIL) : List.of(DATA_USE));
      // Only a Chairperson can open the DAC Datasets page. A Member reads the data use fields.
      case Dacs dacs ->
          new Permitted(
              "dacIds",
              caller.roles().contains(UserRoles.ADMIN)
                      || !Collections.disjoint(caller.chairDacIds(), dacs.dacIds())
                  ? List.of(DAC_TABLE, DATA_USE)
                  : List.of(DATA_USE));
      case DacLibrary ignored ->
          throw new IllegalArgumentException("No search request sends the DAC library scope");
    };
  }
}
