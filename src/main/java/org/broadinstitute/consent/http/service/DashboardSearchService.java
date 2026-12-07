package org.broadinstitute.consent.http.service;

import java.util.List;
import org.broadinstitute.consent.http.models.DashboardSummary.DataLibrary;
import org.broadinstitute.consent.http.models.DashboardSummary.InstitutionLibrary;
import org.broadinstitute.consent.http.models.User;

/**
 * The search counts shared by the role-specific dashboards. {@code dashboardSearch.provider} in the
 * configuration selects the implementation.
 */
public interface DashboardSearchService {

  DataLibrary getDataLibraryCounts(User user);

  /** Sums the nine tabs shown by My Data Submissions for records owned or managed by the user. */
  long getDataSubmissionCount(User user);

  /**
   * Data Library counts scoped to public studies and studies in the caller's DACs and, for chairs
   * only, the dataset count shown by My DAC's Datasets. The PostgreSQL provider also counts studies
   * the caller created or keeps, and a dataset the caller created without its study.
   */
  DacSearchCounts getDacSearchCounts(User user, boolean isChair, List<Integer> dacIds);

  /** The published datasets that users of the caller's institution created, and their studies. */
  InstitutionLibrary getInstitutionLibraryCounts(User user);

  record DacSearchCounts(DataLibrary dataLibrary, long dacDatasets) {}
}
