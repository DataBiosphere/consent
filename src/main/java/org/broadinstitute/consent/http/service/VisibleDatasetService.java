package org.broadinstitute.consent.http.service;

import com.google.inject.Inject;
import java.util.List;
import org.broadinstitute.consent.http.db.VisibleDatasetDAO;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Library;
import org.jdbi.v3.core.Jdbi;

/** The published datasets that a search may return to a caller, under the rules of one result. */
public class VisibleDatasetService {

  private final VisibleDatasetDAO visibleDatasetDAO;

  @Inject
  public VisibleDatasetService(Jdbi jdbi) {
    this.visibleDatasetDAO = jdbi.onDemand(VisibleDatasetDAO.class);
  }

  public List<Integer> findVisibleDatasetIds(SearchCaller caller, VisibleDatasetRules rules) {
    boolean privileged =
        UserRoles.UNRESTRICTED_VISIBILITY_ROLES.stream().anyMatch(caller.roles()::contains);
    Library library = rules.library();
    return visibleDatasetDAO.findVisibleDatasetIds(
        caller.userId(),
        caller.email(),
        privileged,
        rules.publicRule(),
        rules.approvedRule(),
        rules.ownedByCaller(),
        library != null,
        library == null ? null : library.institutionId(),
        library == null ? List.of() : List.copyOf(library.institutionNames()),
        library == null ? List.of() : List.copyOf(library.tags()));
  }
}
