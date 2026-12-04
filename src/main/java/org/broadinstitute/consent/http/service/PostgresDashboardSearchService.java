package org.broadinstitute.consent.http.service;

import java.util.List;
import org.broadinstitute.consent.http.db.DashboardSearchCountDAO;
import org.broadinstitute.consent.http.db.DashboardSearchCountDAO.DashboardSearchCounts;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.DashboardSummary.DataLibrary;
import org.broadinstitute.consent.http.models.DashboardSummary.InstitutionLibrary;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.FullLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.jdbi.v3.core.Jdbi;

/** Researcher dashboard counts in PostgreSQL; the DAC and Signing Official ones stay in ES. */
public class PostgresDashboardSearchService implements DashboardSearchService {

  private static final VisibleDatasetRules LIBRARY =
      new VisibleDatasetRules(true, false, false, false, new FullLibrary());
  private static final VisibleDatasetRules APPROVED_LIBRARY =
      new VisibleDatasetRules(true, false, false, true, new FullLibrary());
  private static final VisibleDatasetRules OWNED =
      new VisibleDatasetRules(false, false, false, false, new OwnedByCaller());

  private final DashboardSearchCountDAO dashboardSearchCountDAO;
  private final VisibleDatasetService visibleDatasetService;
  private final ElasticSearchDashboardSearchService elasticSearchDashboardSearchService;

  public PostgresDashboardSearchService(
      Jdbi jdbi,
      VisibleDatasetService visibleDatasetService,
      ElasticSearchDashboardSearchService elasticSearchDashboardSearchService) {
    this.dashboardSearchCountDAO = jdbi.onDemand(DashboardSearchCountDAO.class);
    this.visibleDatasetService = visibleDatasetService;
    this.elasticSearchDashboardSearchService = elasticSearchDashboardSearchService;
  }

  /** Studies and assets ignore DAC approval; the dataset count applies it, as the library does. */
  @Override
  public DataLibrary getDataLibraryCounts(User user) {
    SearchCaller caller = SearchCaller.of(user);
    DashboardSearchCounts counts = countVisible(caller, LIBRARY);
    long approvedDatasets =
        dashboardSearchCountDAO.countDatasetsWithStudy(
            visibleDatasetService.findVisibleDatasetIds(caller, APPROVED_LIBRARY));
    return new DataLibrary(
        counts.studies(), approvedDatasets, counts.models(), counts.workspaces());
  }

  @Override
  public long getDataSubmissionCount(User user) {
    if (!user.hasUserRole(UserRoles.DATASUBMITTER)) {
      return 0;
    }
    return countVisible(SearchCaller.of(user), OWNED).submissionTotal();
  }

  @Override
  public DacSearchCounts getDacSearchCounts(boolean isChair, List<Integer> dacIds) {
    return elasticSearchDashboardSearchService.getDacSearchCounts(isChair, dacIds);
  }

  @Override
  public InstitutionLibrary getInstitutionLibraryCounts(Integer institutionId) {
    return elasticSearchDashboardSearchService.getInstitutionLibraryCounts(institutionId);
  }

  private DashboardSearchCounts countVisible(SearchCaller caller, VisibleDatasetRules rules) {
    return dashboardSearchCountDAO.countDatasets(
        visibleDatasetService.findVisibleDatasetIds(caller, rules));
  }
}
