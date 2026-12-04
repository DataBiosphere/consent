package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.DashboardSummary.DataLibrary;
import org.broadinstitute.consent.http.models.DashboardSummary.InstitutionLibrary;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.DashboardSearchService.DacSearchCounts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PostgresDashboardSearchServiceTest extends DAOTestHelper {

  private static final String PUBLIC_ASSETS =
      "{\"study\": {\"assets\": {\"models\": [{}, {}], \"workspaces\": [{}]}}}";
  private static final String PRIVATE_ASSETS = "{\"study\": {\"assets\": {\"models\": [{}]}}}";

  private final ElasticSearchDashboardSearchService elasticSearch =
      mock(ElasticSearchDashboardSearchService.class);
  private PostgresDashboardSearchService service;
  private User publicStudyCreator;
  private User privateStudyCreator;
  private User custodian;

  /**
   * A public study with an open and an unapproved controlled dataset, and a study that is not
   * public with one open dataset. Each study's assets are in the documents of all its datasets.
   */
  @BeforeEach
  void setUp() {
    service =
        new PostgresDashboardSearchService(jdbi, new VisibleDatasetService(jdbi), elasticSearch);
    publicStudyCreator = createUserWithRole(UserRoles.DATASUBMITTER.getRoleId());
    privateStudyCreator = createUserWithRole(UserRoles.DATASUBMITTER.getRoleId());
    custodian = createUserWithRole(UserRoles.DATASUBMITTER.getRoleId());

    Integer publicStudy = study(true, publicStudyCreator);
    studyDAO.insertStudyProperty(
        publicStudy, "dataCustodianEmail", "Json", "[\"%s\"]".formatted(custodian.getEmail()));
    published(publicStudy, "open", PUBLIC_ASSETS);
    published(publicStudy, "controlled", PUBLIC_ASSETS);
    published(study(false, privateStudyCreator), "open", PRIVATE_ASSETS);
  }

  private Integer study(boolean publicVisibility, User creator) {
    return studyDAO.insertStudy(
        "study " + UUID.randomUUID(),
        "description",
        "pi",
        null,
        List.of(),
        publicVisibility,
        creator.getUserId(),
        UUID.randomUUID());
  }

  private Integer dataset(Integer studyId, String accessManagement) {
    Integer creatorId = studyDAO.findStudyById(studyId).getCreateUserId();
    Integer datasetId =
        datasetDAO.insertDataset("dataset " + UUID.randomUUID(), creatorId, null, null, null);
    datasetDAO.updateStudyId(datasetId, studyId);
    executeSql(
        ("INSERT INTO dataset_property (dataset_id, property_key, schema_property, property_value,"
                + " property_type, create_date) VALUES (%d, 1, 'accessManagement', '%s', 'String',"
                + " NOW())")
            .formatted(datasetId, accessManagement));
    return datasetId;
  }

  private void published(Integer studyId, String accessManagement, String document) {
    publish(dataset(studyId, accessManagement), document);
  }

  private void publish(Integer datasetId, String document) {
    executeSql(
        "INSERT INTO dataset_search_document (dataset_id, document) VALUES (%d, '%s')"
            .formatted(datasetId, document));
  }

  private User loaded(User user) {
    return userDAO.findUserById(user.getUserId());
  }

  @Test
  void countsPublicStudiesAndApprovedDatasetsForAnUnprivilegedResearcher() {
    assertEquals(new DataLibrary(1, 1, 2, 1), service.getDataLibraryCounts(loaded(createUser())));
  }

  @Test
  void countsEveryStudyForARoleThatSeesStudiesThatAreNotPublic() {
    User admin = createUserWithRole(UserRoles.ADMIN.getRoleId());

    assertEquals(new DataLibrary(2, 2, 3, 1), service.getDataLibraryCounts(loaded(admin)));
  }

  @Test
  void countsTheStudyThatIsNotPublicForItsCreator() {
    User researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    Integer ownStudy = study(false, researcher);
    published(ownStudy, "open", PRIVATE_ASSETS);

    assertEquals(new DataLibrary(2, 2, 3, 1), service.getDataLibraryCounts(loaded(researcher)));
  }

  @Test
  void countsTheStudyThatIsNotPublicForItsDataCustodian() {
    User researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    Integer keptStudy = study(false, publicStudyCreator);
    studyDAO.insertStudyProperty(
        keptStudy, "dataCustodianEmail", "Json", "[\"%s\"]".formatted(researcher.getEmail()));
    published(keptStudy, "open", PRIVATE_ASSETS);

    assertEquals(new DataLibrary(2, 2, 3, 1), service.getDataLibraryCounts(loaded(researcher)));
  }

  @Test
  void countsTheDatasetThatIsNotPublicForItsCreator() {
    User researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    Integer othersStudy = study(false, privateStudyCreator);
    Integer datasetId = dataset(othersStudy, "open");
    executeSql(
        "UPDATE dataset SET create_user_id = %d WHERE dataset_id = %d"
            .formatted(researcher.getUserId(), datasetId));
    publish(datasetId, PRIVATE_ASSETS);

    assertEquals(new DataLibrary(2, 2, 3, 1), service.getDataLibraryCounts(loaded(researcher)));
  }

  @Test
  void leavesOutADatasetWithNoStudy() {
    Integer datasetId =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(), publicStudyCreator.getUserId(), null, null, null);
    publish(datasetId, "{}");

    assertEquals(new DataLibrary(1, 1, 2, 1), service.getDataLibraryCounts(loaded(createUser())));
    assertEquals(6, service.getDataSubmissionCount(loaded(publicStudyCreator)));
  }

  @Test
  void countsADatasetThatItsDacApproved() {
    Integer studyId = study(true, publicStudyCreator);
    Integer datasetId = dataset(studyId, "controlled");
    executeSql("UPDATE dataset SET dac_approval = true WHERE dataset_id = %d".formatted(datasetId));
    publish(datasetId, "{}");

    assertEquals(new DataLibrary(2, 2, 2, 1), service.getDataLibraryCounts(loaded(createUser())));
  }

  @Test
  void countsTheStudyAndAssetsOfADatasetThatItsDacHasNotApproved() {
    published(study(true, publicStudyCreator), "controlled", PRIVATE_ASSETS);

    assertEquals(new DataLibrary(2, 1, 3, 1), service.getDataLibraryCounts(loaded(createUser())));
  }

  @Test
  void leavesOutADatasetThatIsNotPublished() {
    dataset(study(true, publicStudyCreator), "open");

    assertEquals(new DataLibrary(1, 1, 2, 1), service.getDataLibraryCounts(loaded(createUser())));
  }

  @Test
  void countsAnAssetValueThatIsNotAListAsNothing() {
    published(
        study(true, publicStudyCreator),
        "open",
        "{\"study\": {\"assets\": {\"models\": {\"id\": 1}, \"workspaces\": \"one\"}}}");

    assertEquals(new DataLibrary(2, 2, 2, 1), service.getDataLibraryCounts(loaded(createUser())));
  }

  @Test
  void countsTheSubmissionsOfAStudyCreator() {
    // One study, its two datasets and its three assets.
    assertEquals(6, service.getDataSubmissionCount(loaded(publicStudyCreator)));
    // One study that is not public, one dataset, one model.
    assertEquals(3, service.getDataSubmissionCount(loaded(privateStudyCreator)));
  }

  @Test
  void countsTheSubmissionsOfADataCustodian() {
    // The public study, its two datasets and its three assets.
    assertEquals(6, service.getDataSubmissionCount(loaded(custodian)));
  }

  @Test
  void countsEverySubmissionAssetType() {
    User submitter = createUserWithRole(UserRoles.DATASUBMITTER.getRoleId());
    published(
        study(false, submitter),
        "open",
        """
        {"study": {"assets": {"models": [{}], "workspaces": [{}], "clinicalTrials": [{}],
          "biospecimens": [{}], "publications": [{}], "presentations": [{}],
          "intellectualProperties": [{}], "fundingResources": [{}]}}}
        """);

    assertEquals(9, service.getDataSubmissionCount(loaded(submitter)));
  }

  @Test
  void countsNoSubmissionsForAUserWithoutTheDataSubmitterRole() {
    User researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    published(study(true, researcher), "open", PUBLIC_ASSETS);

    assertEquals(0, service.getDataSubmissionCount(loaded(researcher)));
  }

  @Test
  void countsNoSubmissionsForADataSubmitterWhoOwnsNothing() {
    User submitter = createUserWithRole(UserRoles.DATASUBMITTER.getRoleId());

    assertEquals(0, service.getDataSubmissionCount(loaded(submitter)));
  }

  @Test
  void takesTheDacAndInstitutionCountsFromElasticsearch() {
    DacSearchCounts dacCounts = new DacSearchCounts(new DataLibrary(1, 2, 3, 4), 5);
    InstitutionLibrary institutionCounts = new InstitutionLibrary(6, 7);
    when(elasticSearch.getDacSearchCounts(true, List.of(1))).thenReturn(dacCounts);
    when(elasticSearch.getInstitutionLibraryCounts(8)).thenReturn(institutionCounts);

    assertSame(dacCounts, service.getDacSearchCounts(true, List.of(1)));
    assertSame(institutionCounts, service.getInstitutionLibraryCounts(8));
  }
}
