package org.broadinstitute.consent.http.service;

import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.db.DashboardSearchCountDAO;
import org.broadinstitute.consent.http.db.DashboardSearchCountDAO.DashboardSearchCounts;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.DashboardSummary.DataLibrary;
import org.broadinstitute.consent.http.models.DashboardSummary.InstitutionLibrary;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.DacLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Dacs;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.FullLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.jdbi.v3.core.Jdbi;

/** Researcher and DAC dashboard counts in PostgreSQL; the Signing Official ones stay in ES. */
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

  /** A chair's DAC dataset count takes neither rule and includes datasets with no study. */
  @Override
  public DacSearchCounts getDacSearchCounts(User user, boolean isChair, List<Integer> dacIds) {
    SearchCaller caller = SearchCaller.of(user);
    Set<Integer> dacs = Set.copyOf(dacIds);
    DashboardSearchCounts counts =
        countVisible(
            caller, new VisibleDatasetRules(true, false, false, false, new DacLibrary(dacs)));
    long approvedDatasets =
        dashboardSearchCountDAO.countDatasetsWithStudy(
            visibleDatasetService.findVisibleDatasetIds(
                caller, new VisibleDatasetRules(true, false, false, true, new DacLibrary(dacs))));
    long dacDatasets =
        isChair
            ? visibleDatasetService
                .findVisibleDatasetIds(
                    caller, new VisibleDatasetRules(false, false, false, false, new Dacs(dacs)))
                .size()
            : 0;
    return new DacSearchCounts(
        new DataLibrary(counts.studies(), approvedDatasets, counts.models(), counts.workspaces()),
        dacDatasets);
  }

  @Override
  public InstitutionLibrary getInstitutionLibraryCounts(Integer institutionId) {
    return elasticSearchDashboardSearchService.getInstitutionLibraryCounts(institutionId);
  }

  private DashboardSearchCounts countVisible(SearchCaller caller, VisibleDatasetRules rules) {
    List<Integer> datasetIds = visibleDatasetService.findVisibleDatasetIds(caller, rules);
    List<Integer> studyDatasetIds =
        rules.publicRule()
            ? visibleDatasetService.findDatasetIdsWithVisibleStudy(caller, rules)
            : datasetIds;
    return dashboardSearchCountDAO.countDatasets(datasetIds, studyDatasetIds);
  }
}
