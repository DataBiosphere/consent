package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import java.util.List;
import org.broadinstitute.consent.http.db.VisibleDatasetDAO;
import org.broadinstitute.consent.http.db.VisibleDatasetQuery;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.DacLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Dacs;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Datasets;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Library;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Study;
import org.jdbi.v3.core.Jdbi;

/** The published datasets that a search may return to a caller, under the rules of one result. */
public class VisibleDatasetService {

  private final VisibleDatasetDAO visibleDatasetDAO;

  @Inject
  public VisibleDatasetService(Jdbi jdbi) {
    this.visibleDatasetDAO = jdbi.onDemand(VisibleDatasetDAO.class);
  }

  public List<Integer> findVisibleDatasetIds(SearchCaller caller, VisibleDatasetRules rules) {
    return find(caller, rules, true);
  }

  /**
   * The visible datasets whose study the caller may also see: the dataset creator grant shows a
   * dataset that is not public, but not its study or the study's assets.
   */
  public List<Integer> findDatasetIdsWithVisibleStudy(
      SearchCaller caller, VisibleDatasetRules rules) {
    return find(caller, rules, false);
  }

  private List<Integer> find(
      SearchCaller caller, VisibleDatasetRules rules, boolean datasetCreatorGrant) {
    DacLibrary dacLibrary = rules.scope() instanceof DacLibrary d ? d : null;
    boolean privileged =
        dacLibrary == null
            && UserRoles.UNRESTRICTED_VISIBILITY_ROLES.stream().anyMatch(caller.roles()::contains);
    Library library = rules.scope() instanceof Library l ? l : null;
    return visibleDatasetDAO.findVisibleDatasetIds(
        new VisibleDatasetQuery(
            caller.userId(),
            caller.email(),
            privileged,
            rules.publicRule(),
            datasetCreatorGrant,
            rules.memberGrant(),
            List.copyOf(caller.dacIds()),
            rules.submittedDarGrant(),
            rules.approvedRule(),
            rules.scope() instanceof OwnedByCaller,
            library != null,
            library == null ? null : library.institutionId(),
            library == null ? List.of() : List.copyOf(library.institutionNames()),
            library == null ? List.of() : List.copyOf(library.tags()),
            dacLibrary != null,
            dacLibrary == null ? List.of() : List.copyOf(dacLibrary.dacIds()),
            rules.scope() instanceof Study,
            rules.scope() instanceof Study(int studyId) ? studyId : null,
            rules.scope() instanceof Datasets,
            rules.scope() instanceof Datasets(var ids) ? List.copyOf(ids) : List.of(),
            rules.scope() instanceof Dacs,
            rules.scope() instanceof Dacs(var ids) ? List.copyOf(ids) : List.of()));
  }
}
