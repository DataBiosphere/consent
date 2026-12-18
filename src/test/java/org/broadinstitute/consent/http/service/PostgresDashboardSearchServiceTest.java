package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.DashboardSummary.DataLibrary;
import org.broadinstitute.consent.http.models.DashboardSummary.InstitutionLibrary;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.UserRole;
import org.broadinstitute.consent.http.service.DashboardSearchService.DacSearchCounts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class PostgresDashboardSearchServiceTest extends DAOTestHelper {

  private static final String PUBLIC_ASSETS =
      "{\"study\": {\"assets\": {\"models\": [{}, {}], \"workspaces\": [{}]}}}";
  private static final String PRIVATE_ASSETS = "{\"study\": {\"assets\": {\"models\": [{}]}}}";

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
    service = new PostgresDashboardSearchService(jdbi, new VisibleDatasetService(jdbi));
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

  /** Stores the document with the dataset's current study, if it has one. */
  private void publish(Integer datasetId, String document) {
    executeSql(
        """
        INSERT INTO dataset_search_document (dataset_id, document)
        SELECT d.dataset_id,
               CASE WHEN d.study_id IS NULL THEN j.doc
                    ELSE jsonb_set(j.doc, '{study}',
                        COALESCE(j.doc -> 'study', '{}') || jsonb_build_object('studyId', d.study_id))
               END
        FROM dataset d, (SELECT CAST('%s' AS jsonb) AS doc) j
        WHERE d.dataset_id = %d
        """
            .formatted(document, datasetId));
  }

  /** Moves the dataset to another study without refreshing its document. */
  private void moveWithoutRefresh(Integer datasetId, Integer studyId) {
    datasetDAO.updateStudyId(datasetId, studyId);
  }

  private Integer createdBy(Integer datasetId, User creator) {
    executeSql(
        "UPDATE dataset SET create_user_id = %d WHERE dataset_id = %d"
            .formatted(creator.getUserId(), datasetId));
    return datasetId;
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
  void countsOnlyTheDatasetThatIsNotPublicForItsCreator() {
    User researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    Integer othersStudy = study(false, privateStudyCreator);
    publish(createdBy(dataset(othersStudy, "open"), researcher), PRIVATE_ASSETS);

    assertEquals(new DataLibrary(1, 2, 2, 1), service.getDataLibraryCounts(loaded(researcher)));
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
  void leavesOutTheAssetsOfTheFormerStudyOfAMovedDataset() {
    User researcher = loaded(createUser());
    Integer hiddenStudy = study(false, privateStudyCreator);
    Integer datasetId = dataset(hiddenStudy, "open");
    publish(datasetId, PRIVATE_ASSETS);
    assertEquals(new DataLibrary(1, 1, 2, 1), service.getDataLibraryCounts(researcher));

    moveWithoutRefresh(datasetId, study(true, publicStudyCreator));

    assertEquals(new DataLibrary(2, 2, 2, 1), service.getDataLibraryCounts(researcher));
  }

  @Test
  void readsAStudysAssetsFromALaterDatasetWhenTheFirstHasAnOutOfDateDocument() {
    Integer studyId = study(true, publicStudyCreator);
    Integer movedIn = dataset(study(false, privateStudyCreator), "open");
    publish(movedIn, PRIVATE_ASSETS);
    moveWithoutRefresh(movedIn, studyId);
    published(studyId, "open", PUBLIC_ASSETS);

    assertEquals(new DataLibrary(2, 3, 4, 2), service.getDataLibraryCounts(loaded(createUser())));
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

  /**
   * A chair of DACs A and B, beside the public study and the study of another submitter: a study
   * that is not public in each of A, B and an unrelated DAC C, and a dataset in A with no study.
   */
  private User chairOfTwoDacs() {
    Integer dacA =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", custodian.getUserId());
    Integer dacB =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", custodian.getUserId());
    Integer dacC =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", custodian.getUserId());
    publishInDac(dataset(study(false, publicStudyCreator), "open"), dacA, PRIVATE_ASSETS);
    publishInDac(
        dataset(study(false, publicStudyCreator), "controlled"),
        dacB,
        "{\"study\": {\"assets\": {\"workspaces\": [{}, {}]}}}");
    publishInDac(dataset(study(false, publicStudyCreator), "open"), dacC, PRIVATE_ASSETS);
    publishInDac(
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(), publicStudyCreator.getUserId(), null, null, null),
        dacA,
        "{}");
    User chair = createUserWithRoleInDac(UserRoles.CHAIRPERSON.getRoleId(), dacA);
    dacDAO.addDacMember(
        UserRoles.CHAIRPERSON.getRoleId(), chair.getUserId(), dacB, chair.getUserId());
    return loaded(chair);
  }

  private void publishInDac(Integer datasetId, Integer dacId, String document) {
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dacId, datasetId));
    publish(datasetId, document);
  }

  private static List<Integer> dacIdsOf(User user) {
    return user.getRoles().stream()
        .map(UserRole::getDacId)
        .filter(Objects::nonNull)
        .distinct()
        .toList();
  }

  @Test
  void countsThePublicStudiesAndTheDacsOfAChairOfTwoDacs() {
    User chair = chairOfTwoDacs();

    // The public study and the studies in A and B count; DAC C and the chair role add none.
    // Of the four datasets with a study, the open ones in the public study and in A count.
    assertEquals(
        new DacSearchCounts(new DataLibrary(3, 2, 3, 3), 3),
        service.getDacSearchCounts(chair, true, dacIdsOf(chair)));
  }

  @Test
  void countsTheChairsOwnStudyThatIsNotPublicInAnotherDac() {
    User chair = chairOfTwoDacs();
    Integer dacD =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", custodian.getUserId());
    Integer ownStudy = study(false, chair);
    publishInDac(createdBy(dataset(ownStudy, "open"), publicStudyCreator), dacD, PRIVATE_ASSETS);

    assertEquals(
        new DacSearchCounts(new DataLibrary(4, 3, 4, 3), 3),
        service.getDacSearchCounts(chair, true, dacIdsOf(chair)));
  }

  @Test
  void countsTheStudyThatIsNotPublicInAnotherDacForItsDataCustodian() {
    User chair = chairOfTwoDacs();
    Integer dacD =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", custodian.getUserId());
    Integer keptStudy = study(false, publicStudyCreator);
    studyDAO.insertStudyProperty(
        keptStudy, "dataCustodianEmail", "Json", "[\"%s\"]".formatted(chair.getEmail()));
    publishInDac(dataset(keptStudy, "open"), dacD, PRIVATE_ASSETS);

    assertEquals(
        new DacSearchCounts(new DataLibrary(4, 3, 4, 3), 3),
        service.getDacSearchCounts(chair, true, dacIdsOf(chair)));
  }

  @Test
  void countsOnlyTheDatasetThatIsNotPublicInAnotherDacForItsCreator() {
    User chair = chairOfTwoDacs();
    Integer dacD =
        dacDAO.createDac("dac " + UUID.randomUUID(), "description", custodian.getUserId());
    Integer othersStudy = study(false, publicStudyCreator);
    publishInDac(createdBy(dataset(othersStudy, "open"), chair), dacD, PRIVATE_ASSETS);

    assertEquals(
        new DacSearchCounts(new DataLibrary(3, 3, 3, 3), 3),
        service.getDacSearchCounts(chair, true, dacIdsOf(chair)));
  }

  @Test
  void countsNoDacDatasetsForAMember() {
    User chair = chairOfTwoDacs();
    Integer dacA = dacIdsOf(chair).getFirst();
    User member = loaded(createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dacA));

    DacSearchCounts counts = service.getDacSearchCounts(member, false, dacIdsOf(member));

    assertEquals(0, counts.dacDatasets());
    assertEquals(2, counts.dataLibrary().studies());
  }

  @Test
  void countsOnlyThePublicStudiesForAChairWithNoDac() {
    chairOfTwoDacs();
    User chair = loaded(createUserWithRole(UserRoles.CHAIRPERSON.getRoleId()));

    assertEquals(
        new DacSearchCounts(new DataLibrary(1, 1, 2, 1), 0),
        service.getDacSearchCounts(chair, true, List.of()));
  }

  /** Only the dataset creator's institution decides, whatever the study and the rules. */
  private User officialOfAnInstitutionWithSubmissions() {
    User official = createUserWithInstitution();
    User submitter =
        createUserWithRole(UserRoles.DATASUBMITTER.getRoleId(), official.getInstitutionId());
    Integer study = study(false, submitter);
    published(study, "open", PRIVATE_ASSETS);
    published(study, "controlled", PRIVATE_ASSETS);
    dataset(study, "open");
    publish(
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(), submitter.getUserId(), null, null, null),
        "{}");
    User otherSubmitter =
        createUserWithRole(
            UserRoles.DATASUBMITTER.getRoleId(), createUserWithInstitution().getInstitutionId());
    Integer otherStudy = study(true, otherSubmitter);
    published(otherStudy, "open", PUBLIC_ASSETS);
    publish(createdBy(dataset(otherStudy, "open"), submitter), PUBLIC_ASSETS);
    publish(createdBy(dataset(study, "open"), otherSubmitter), PRIVATE_ASSETS);
    return official;
  }

  @Test
  void countsThePublishedSubmissionsOfTheInstitutionWithNeitherRule() {
    User official = officialOfAnInstitutionWithSubmissions();

    // Four published datasets, one of them with no study, in two studies.
    assertEquals(new InstitutionLibrary(4, 2), service.getInstitutionLibraryCounts(official));
  }

  @Test
  void countsNothingForAnInstitutionWithNoSubmissions() {
    officialOfAnInstitutionWithSubmissions();

    assertEquals(
        new InstitutionLibrary(0, 0),
        service.getInstitutionLibraryCounts(createUserWithInstitution()));
  }

  @Test
  void countsTheSameForACallerWithoutTheSigningOfficialRole() {
    User official = officialOfAnInstitutionWithSubmissions();
    User researcher =
        loaded(createUserWithRole(UserRoles.RESEARCHER.getRoleId(), official.getInstitutionId()));

    assertEquals(
        service.getInstitutionLibraryCounts(official),
        service.getInstitutionLibraryCounts(researcher));
  }
}
