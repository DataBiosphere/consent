package org.broadinstitute.consent.http.service;

import java.util.List;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.DashboardSummary.DataLibrary;
import org.broadinstitute.consent.http.models.DashboardSummary.InstitutionLibrary;
import org.broadinstitute.consent.http.models.User;

/**
 * The search counts shared by the role-specific dashboards. {@code dashboardSearch.provider} in the
 * configuration selects the implementation.
 */
public interface DashboardSearchService {

  default DataLibrary getDataLibraryCounts(User user) {
    return getDataLibraryCounts(!user.hasAnyUserRole(UserRoles.UNRESTRICTED_VISIBILITY_ROLES));
  }

  DataLibrary getDataLibraryCounts(boolean restrictToPublicVisibility);

  /** Sums the nine tabs shown by My Data Submissions for records owned or managed by the user. */
  long getDataSubmissionCount(User user);

  /**
   * Data Library counts scoped to public studies or the caller's DACs and, for chairs only, the
   * dataset count shown by My DAC's Datasets.
   */
  DacSearchCounts getDacSearchCounts(boolean isChair, List<Integer> dacIds);

  InstitutionLibrary getInstitutionLibraryCounts(Integer institutionId);

  record DacSearchCounts(DataLibrary dataLibrary, long dacDatasets) {}
}
