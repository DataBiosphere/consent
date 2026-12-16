package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.DacLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Dacs;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Datasets;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.FullLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Library;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Scope;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Study;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.SearchScope;
import org.broadinstitute.consent.http.service.search.SearchView;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class VisibleDatasetServiceTest extends DAOTestHelper {

  private static final VisibleDatasetRules NO_RULES =
      new VisibleDatasetRules(false, false, false, false, new FullLibrary());
  private static final VisibleDatasetRules PUBLIC_RULE =
      new VisibleDatasetRules(true, false, false, false, new FullLibrary());
  private static final VisibleDatasetRules APPROVED_RULE =
      new VisibleDatasetRules(false, false, false, true, new FullLibrary());
  private static final VisibleDatasetRules OWNED = in(new OwnedByCaller());

  private static VisibleDatasetRules in(Scope scope) {
    return new VisibleDatasetRules(false, false, false, false, scope);
  }

  private VisibleDatasetService service;
  private User owner;

  @BeforeEach
  void setUpService() {
    service = new VisibleDatasetService(jdbi);
    owner = createUser();
  }

  private List<Integer> visible(User user, VisibleDatasetRules rules) {
    return service.findVisibleDatasetIds(
        SearchCaller.of(userDAO.findUserById(user.getUserId())), rules);
  }

  private List<Integer> withVisibleStudy(User user, VisibleDatasetRules rules) {
    return service.findDatasetIdsWithVisibleStudy(
        SearchCaller.of(userDAO.findUserById(user.getUserId())), rules);
  }

  private Integer study(boolean publicVisibility) {
    return studyDAO.insertStudy(
        "study " + UUID.randomUUID(),
        "description",
        "pi",
        null,
        List.of(),
        publicVisibility,
        owner.getUserId(),
        UUID.randomUUID());
  }

  private Integer dataset(Integer studyId, User creator) {
    Integer datasetId =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(), creator.getUserId(), null, null, null);
    if (studyId != null) {
      datasetDAO.updateStudyId(datasetId, studyId);
    }
    return datasetId;
  }

  private Integer published(Integer studyId) {
    Integer datasetId = dataset(studyId, owner);
    publish(datasetId);
    return datasetId;
  }

  private void publish(Integer datasetId) {
    executeSql(
        "INSERT INTO dataset_search_document (dataset_id, document) VALUES (%d, '{}')"
            .formatted(datasetId));
  }

  private void studyProperty(Integer studyId, String key, String json) {
    studyDAO.insertStudyProperty(studyId, key, "Json", json);
  }

  private List<Integer> forRowView(User user, SearchView rowView) {
    SearchCaller caller = SearchCaller.of(userDAO.findUserById(user.getUserId()));
    TypedSearchRequest request =
        new TypedSearchRequest(
            rowView,
            null,
            new SearchScope.Library(null),
            null,
            List.of(),
            List.of(),
            null,
            null,
            null);
    return service.findVisibleDatasetIds(new AuthorizedSearch(request, caller, Set.of()), rowView);
  }

  @Test
  void testTheRowViewPicksTheFinderThatMatchesWhatTheViewShows() {
    User creator = createUser();
    Integer theirs = dataset(study(false), creator);
    publish(theirs);

    assertEquals(List.of(theirs), forRowView(creator, SearchView.DATASETS));
    assertEquals(List.of(), forRowView(creator, SearchView.STUDIES));
    assertEquals(List.of(), forRowView(creator, SearchView.ASSETS));
    assertEquals(List.of(theirs), forRowView(owner, SearchView.DATASETS));
    assertEquals(List.of(theirs), forRowView(owner, SearchView.STUDIES));
    assertEquals(List.of(theirs), forRowView(owner, SearchView.ASSETS));
  }

  private void datasetProperty(Integer datasetId, String schemaProperty, String value) {
    jdbi.useHandle(
        handle ->
            handle
                .createUpdate(
                    "INSERT INTO dataset_property (dataset_id, property_key, schema_property, property_value,"
                        + " property_type, create_date) VALUES (:id, 1, :schema, :value, 'String',"
                        + " NOW())")
                .bind("id", datasetId)
                .bind("schema", schemaProperty)
                .bind("value", value)
                .execute());
  }

  private Integer institution(String name) {
    return institutionDAO.insertInstitution(
        name, null, null, null, null, null, null, null, null, owner.getUserId());
  }

  private Integer dac() {
    return dacDAO.createDac("dac " + UUID.randomUUID(), "description", owner.getUserId());
  }

  private Integer publishedInDac(Integer studyId, Integer dacId) {
    Integer datasetId = published(studyId);
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dacId, datasetId));
    return datasetId;
  }

  private void dar(User researcher, Integer datasetId, boolean submitted, String status) {
    Integer collectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), researcher.getUserId());
    String referenceId = UUID.randomUUID().toString();
    DataAccessRequestData data = new DataAccessRequestData();
    data.setStatus(status);
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, researcher.getUserId(), data, null);
    dataAccessRequestDAO.insertDARDatasetRelation(referenceId, datasetId);
    if (!submitted) {
      executeSql(
          "UPDATE data_access_request SET submission_date = NULL WHERE reference_id = '%s'"
              .formatted(referenceId));
    }
  }

  @Test
  void testOnlyPublishedDatasetsAreReturned() {
    Integer studyId = study(true);
    Integer publishedId = published(studyId);
    dataset(studyId, owner);

    assertEquals(List.of(publishedId), visible(createUser(), NO_RULES));
  }

  @Test
  void testAPrivateStudyIsHiddenFromAResearcherAndShownToItsCreator() {
    Integer publicId = published(study(true));
    Integer privateId = published(study(false));

    assertEquals(List.of(publicId), visible(createUser(), PUBLIC_RULE));
    assertEquals(List.of(publicId, privateId), visible(owner, PUBLIC_RULE));
  }

  @ParameterizedTest
  @EnumSource(
      value = UserRoles.class,
      names = {"CHAIRPERSON", "DATASUBMITTER", "ADMIN", "SIGNINGOFFICIAL"})
  void testAPrivilegedRoleSeesAPrivateStudy(UserRoles role) {
    Integer privateId = published(study(false));

    assertEquals(List.of(privateId), visible(createUserWithRole(role.getRoleId()), PUBLIC_RULE));
  }

  @Test
  void testAMemberDoesNotSeeAPrivateStudyInTheLibrary() {
    published(study(false));

    assertEquals(List.of(), visible(createUserWithRole(UserRoles.MEMBER.getRoleId()), PUBLIC_RULE));
  }

  @Test
  void testACustodianSeesAPrivateStudyByTheTrimmedEmailWithRegardToCase() {
    User custodian = createUser();
    Integer studyId = study(false);
    studyProperty(
        studyId,
        "dataCustodianEmail",
        "[\"other@example.org\", \" %s \"]".formatted(custodian.getEmail()));
    Integer privateId = published(studyId);
    User otherCase = createUser();
    studyProperty(
        studyId, "dataCustodianEmail", "[\"%s\"]".formatted(otherCase.getEmail().toUpperCase()));

    assertEquals(List.of(privateId), visible(custodian, PUBLIC_RULE));
    assertEquals(List.of(), visible(otherCase, PUBLIC_RULE));
  }

  @Test
  void testAStudyCreatorSeesAndOwnsADatasetSomeoneElseCreated() {
    User submitter = createUser();
    Integer studyId = study(false);
    Integer datasetId = dataset(studyId, submitter);
    publish(datasetId);

    assertEquals(List.of(datasetId), visible(owner, PUBLIC_RULE));
    assertEquals(List.of(datasetId), visible(owner, OWNED));
  }

  @Test
  void testACustodianEmailIsTrimmedOfTabsAndNewlines() {
    User custodian = createUser();
    Integer studyId = study(false);
    studyProperty(studyId, "dataCustodianEmail", "[\"\\t%s\\n\"]".formatted(custodian.getEmail()));
    Integer datasetId = published(studyId);

    assertEquals(List.of(datasetId), visible(custodian, PUBLIC_RULE));
  }

  @Test
  void testADatasetCreatorSeesOnlyTheirDatasetOfAPrivateStudy() {
    User creator = createUser();
    Integer studyId = study(false);
    Integer theirs = dataset(studyId, creator);
    publish(theirs);
    published(studyId);

    assertEquals(List.of(theirs), visible(creator, PUBLIC_RULE));
  }

  @Test
  void testADatasetCreatorGetsNoVisibleStudyWhereTheStudyOwnerDoes() {
    User creator = createUser();
    Integer studyId = study(false);
    Integer theirs = dataset(studyId, creator);
    publish(theirs);

    assertEquals(List.of(), withVisibleStudy(creator, PUBLIC_RULE));
    assertEquals(List.of(theirs), withVisibleStudy(owner, PUBLIC_RULE));
  }

  @Test
  void testTheDacLibraryShowsTheCallersOwnStudyInAnotherDac() {
    Integer datasetId = dataset(study(false), createUser());
    publish(datasetId);
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dac(), datasetId));
    VisibleDatasetRules dacLibrary =
        new VisibleDatasetRules(true, false, false, false, new DacLibrary(Set.of(dac())));

    assertEquals(List.of(datasetId), visible(owner, dacLibrary));
    assertEquals(List.of(), visible(createUser(), dacLibrary));
  }

  @Test
  void testADatasetWithoutAStudyIsVisible() {
    Integer datasetId = published(null);

    assertEquals(List.of(datasetId), visible(createUser(), PUBLIC_RULE));
  }

  @Test
  void testARevocationHasEffectAtCommit() {
    Integer studyId = study(true);
    Integer datasetId = published(studyId);
    User researcher = createUser();
    assertEquals(List.of(datasetId), visible(researcher, PUBLIC_RULE));

    executeSql("UPDATE study SET public_visibility = false WHERE study_id = " + studyId);
    assertEquals(List.of(), visible(researcher, PUBLIC_RULE));

    executeSql("UPDATE study SET public_visibility = true WHERE study_id = " + studyId);
    executeSql("DELETE FROM dataset_search_document WHERE dataset_id = " + datasetId);
    assertEquals(List.of(), visible(researcher, NO_RULES));
  }

  @Test
  void testTheApprovedRuleHidesOnlyAControlledDatasetWithoutApproval() {
    Integer studyId = study(true);
    Integer controlled = published(studyId);
    datasetProperty(controlled, "accessManagement", "controlled");
    Integer approved = published(studyId);
    datasetProperty(approved, "accessManagement", " Controlled ");
    datasetDAO.updateDatasetApproval(true, owner.getUserId(), approved);
    Integer open = published(studyId);
    datasetProperty(open, "accessManagement", "open");
    Integer missing = published(studyId);
    Integer tabbed = published(studyId);
    datasetProperty(tabbed, "accessManagement", "\tcontrolled\n");

    assertEquals(List.of(approved, open, missing), visible(createUser(), APPROVED_RULE));
    assertEquals(
        List.of(controlled, approved, open, missing, tabbed), visible(createUser(), NO_RULES));
  }

  @Test
  void testTheCurrentAccessManagementPropertyWinsOverTheLegacyOne() {
    Integer studyId = study(true);
    Integer legacyControlled = published(studyId);
    datasetProperty(legacyControlled, "consentGroup.accessManagement", "controlled");
    Integer currentOpen = published(studyId);
    datasetProperty(currentOpen, "consentGroup.accessManagement", "controlled");
    datasetProperty(currentOpen, "accessManagement", "open");
    Integer unreadable = published(studyId);
    datasetProperty(unreadable, "accessManagement", "sometimes");
    datasetProperty(unreadable, "consentGroup.accessManagement", "controlled");

    assertEquals(List.of(currentOpen), visible(createUser(), APPROVED_RULE));
  }

  @Test
  void testOwnedDatasetsIgnoreThePublicRule() {
    User custodian = createUser();
    Integer custodianStudy = study(false);
    studyProperty(custodianStudy, "dataCustodianEmail", "[\"%s\"]".formatted(custodian.getEmail()));
    Integer custodianDataset = published(custodianStudy);
    Integer created = dataset(study(false), custodian);
    publish(created);
    published(study(true));

    assertEquals(List.of(custodianDataset, created), visible(custodian, OWNED));
  }

  @Test
  void testALibraryMatchesAnyTagOfTheStudyOrTheDataset() {
    Integer twoTags = study(true);
    studyProperty(twoTags, "data", "{\"tags\": [\"NHGRI\", \"Platform: AnVIL\"]}");
    Integer studyTagged = published(twoTags);
    Integer datasetTagged = published(study(true));
    datasetProperty(datasetTagged, "data", "{\"tags\": [\"dbGaP_dac_name: NHGRI\"]}");
    Integer otherTag = study(true);
    studyProperty(otherTag, "data", "{\"tags\": [\"nhgri\"]}");
    published(otherTag);
    Integer unreadable = study(true);
    studyProperty(unreadable, "data", "not json");
    published(unreadable);
    Integer objectTags = study(true);
    studyProperty(objectTags, "data", "{\"tags\": {\"Platform: AnVIL\": true}}");
    published(objectTags);
    Integer stringTag = study(true);
    studyProperty(stringTag, "data", "{\"tags\": \"Platform: AnVIL\"}");
    Integer stringTagged = published(stringTag);
    Library nhgri = new Library(Set.of("Platform: AnVIL", "dbGaP_dac_name: NHGRI"), Set.of(), null);

    assertEquals(
        List.of(studyTagged, datasetTagged, stringTagged), visible(createUser(), in(nhgri)));
  }

  @Test
  void testALibraryMatchesTheSubmitterInstitution() {
    Integer broad = institution("The Broad Institute of MIT and Harvard");
    User broadSubmitter = createUserWithRole(UserRoles.RESEARCHER.getRoleId(), broad);
    Integer byName = dataset(study(true), broadSubmitter);
    publish(byName);
    Integer elsewhere = institution("Elsewhere");
    User otherSubmitter = createUserWithRole(UserRoles.RESEARCHER.getRoleId(), elsewhere);
    Integer byId = dataset(study(true), otherSubmitter);
    publish(byId);
    published(study(true));

    assertEquals(
        List.of(byName),
        visible(createUser(), in(new Library(Set.of(), Set.of("Broad Institute"), null))));
    assertEquals(
        List.of(byId), visible(createUser(), in(new Library(Set.of(), Set.of(), elsewhere))));
    assertEquals(
        List.of(), visible(createUser(), in(new Library(Set.of(), Set.of("", " "), null))));
  }

  @Test
  void testRulesCombine() {
    Integer tagged = study(false);
    studyProperty(tagged, "data", "{\"tags\": [\"elwazi\"]}");
    Integer hidden = published(tagged);
    Integer shown = published(study(true));
    executeSql(
        "INSERT INTO study_property (study_id, key, type, value) SELECT study_id, 'data', 'Json',"
            + " '{\"tags\": [\"elwazi\"]}' FROM dataset WHERE dataset_id = "
            + shown);
    Library elwazi = new Library(Set.of("elwazi"), Set.of(), null);

    assertEquals(
        List.of(shown),
        visible(createUser(), new VisibleDatasetRules(true, false, false, true, elwazi)));
    assertEquals(
        List.of(hidden, shown),
        visible(owner, new VisibleDatasetRules(true, false, false, true, elwazi)));
  }

  @Test
  void testAMemberSeesTheDatasetsOfTheirDacInAPrivateStudy() {
    Integer dacA = dac();
    Integer dacB = dac();
    Integer studyId = study(false);
    Integer inDacA = publishedInDac(studyId, dacA);
    publishedInDac(studyId, dacB);
    User member = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dacA);
    Study scope = new Study(studyId);

    assertEquals(
        List.of(inDacA), visible(member, new VisibleDatasetRules(true, true, false, false, scope)));
    assertEquals(
        List.of(), visible(member, new VisibleDatasetRules(true, false, false, false, scope)));
  }

  @Test
  void testOnlyASubmittedDarThatIsNotCanceledGrantsItsDatasets() {
    Integer studyId = study(false);
    Integer submitted = published(studyId);
    Integer draft = published(studyId);
    Integer canceled = published(studyId);
    User researcher = createUser();
    dar(researcher, submitted, true, null);
    dar(researcher, draft, false, null);
    dar(researcher, canceled, true, "Canceled");
    Datasets scope = new Datasets(Set.of(submitted, draft, canceled));

    assertEquals(
        List.of(submitted),
        visible(researcher, new VisibleDatasetRules(true, false, true, false, scope)));
    assertEquals(
        List.of(), visible(researcher, new VisibleDatasetRules(true, false, false, false, scope)));
    assertEquals(
        List.of(), visible(createUser(), new VisibleDatasetRules(true, false, true, false, scope)));
  }

  @Test
  void testAScopeIsRequired() {
    assertThrows(
        NullPointerException.class,
        () -> new VisibleDatasetRules(false, false, false, false, null));
  }

  @Test
  void testAGrantOrRuleOutsideItsScopesIsRejected() {
    Scope fullLibrary = new FullLibrary();
    Scope study = new Study(1);
    Scope dacs = new Dacs(Set.of(1));
    Scope dacLibrary = new DacLibrary(Set.of(1));

    assertThrows(
        IllegalArgumentException.class,
        () -> new VisibleDatasetRules(true, true, false, false, fullLibrary));
    assertThrows(
        IllegalArgumentException.class,
        () -> new VisibleDatasetRules(true, true, false, false, dacs));
    assertThrows(
        IllegalArgumentException.class,
        () -> new VisibleDatasetRules(true, false, true, false, study));
    assertThrows(
        IllegalArgumentException.class,
        () -> new VisibleDatasetRules(true, false, false, false, dacs));
    assertThrows(
        IllegalArgumentException.class,
        () -> new VisibleDatasetRules(false, false, false, true, study));
    assertThrows(
        IllegalArgumentException.class,
        () -> new VisibleDatasetRules(true, true, false, false, dacLibrary));
    assertThrows(
        IllegalArgumentException.class,
        () -> new VisibleDatasetRules(false, false, false, true, dacLibrary));
  }

  @Test
  void testTheDacLibraryAcceptsThePublicAndApprovedRules() {
    Scope dacLibrary = new DacLibrary(Set.of(1));

    assertEquals(dacLibrary, new VisibleDatasetRules(true, false, false, true, dacLibrary).scope());
  }

  @Test
  void testTheDacLibraryShowsAStudyThatIsNotPublicOnlyInItsDacs() {
    Integer inDac = dac();
    Integer otherDac = dac();
    Integer publicDataset = published(study(true));
    Integer hiddenInDac = publishedInDac(study(false), inDac);
    publishedInDac(study(false), otherDac);

    assertEquals(
        List.of(publicDataset, hiddenInDac),
        visible(
            createUser(),
            new VisibleDatasetRules(true, false, false, false, new DacLibrary(Set.of(inDac)))));
  }

  @Test
  void testTheStudyScopeKeepsOneStudy() {
    Integer studyId = study(true);
    Integer inStudy = published(studyId);
    published(study(true));

    assertEquals(List.of(inStudy), visible(createUser(), in(new Study(studyId))));
  }

  @Test
  void testTheDatasetScopeKeepsTheListedDatasets() {
    Integer studyId = study(true);
    Integer first = published(studyId);
    published(studyId);
    Integer third = published(studyId);

    assertEquals(
        List.of(first, third), visible(createUser(), in(new Datasets(Set.of(first, third)))));
    assertEquals(List.of(), visible(createUser(), in(new Datasets(Set.of()))));
  }

  @Test
  void testTheDacScopeKeepsTheDacDatasetsOfAnyStudy() {
    Integer dacA = dac();
    Integer privateInDacA = publishedInDac(study(false), dacA);
    publishedInDac(study(true), dac());
    published(study(true));

    assertEquals(List.of(privateInDacA), visible(createUser(), in(new Dacs(Set.of(dacA)))));
    assertEquals(List.of(), visible(createUser(), in(new Dacs(Set.of()))));
  }

  private boolean studyVisible(User user, Integer studyId, boolean datasetCreatorGrant) {
    return service.isStudyVisible(
        SearchCaller.of(userDAO.findUserById(user.getUserId())), studyId, datasetCreatorGrant);
  }

  @Test
  void testAPublicStudyWithoutDatasetsIsVisibleAndAMissingStudyIsNot() {
    User admin = createUserWithRole(UserRoles.ADMIN.getRoleId());
    assertTrue(studyVisible(createUser(), study(true), false));
    assertFalse(studyVisible(admin, Integer.MAX_VALUE, true));
  }

  @Test
  void testAPrivateStudyIsVisibleToItsOwnerAndCustodianOnly() {
    User custodian = createUser();
    Integer studyId = study(false);
    studyProperty(studyId, "dataCustodianEmail", "[\" %s \"]".formatted(custodian.getEmail()));
    assertTrue(studyVisible(owner, studyId, false));
    assertTrue(studyVisible(custodian, studyId, false));
    assertFalse(studyVisible(createUser(), studyId, true));
  }

  @Test
  void testTheDatasetCreatorGrantShowsAStudyOnlyWhenItIsOn() {
    User creator = createUser();
    Integer studyId = study(false);
    dataset(studyId, creator);
    assertTrue(studyVisible(creator, studyId, true));
    assertFalse(studyVisible(creator, studyId, false));
  }

  @Test
  void testAMemberSeesAPrivateStudyOnlyThroughADatasetOfTheirDac() {
    Integer dacId = dac();
    User member = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dacId);
    User otherMember = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dac());
    Integer studyId = study(false);
    Integer datasetId = dataset(studyId, owner); // not published, and no DAC yet
    assertFalse(studyVisible(member, studyId, false));
    executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dacId, datasetId));
    assertTrue(studyVisible(member, studyId, false));
    assertFalse(studyVisible(otherMember, studyId, false));
  }

  @ParameterizedTest
  @EnumSource(
      value = UserRoles.class,
      names = {"CHAIRPERSON", "DATASUBMITTER", "ADMIN", "SIGNINGOFFICIAL"})
  void testAPrivilegedRoleSeesAPrivateStudyById(UserRoles role) {
    assertTrue(studyVisible(createUserWithRole(role.getRoleId()), study(false), false));
  }

  @Test
  void testIdentifiersMatchTheCanonicalFormWithoutRegardToCase() {
    Integer datasetId = dataset(null, owner);
    Dataset dataset = datasetDAO.findDatasetById(datasetId);
    String identifier = dataset.getDatasetIdentifier();
    String lowerCase = identifier.toLowerCase(Locale.ROOT);

    assertEquals(
        Map.of(identifier, datasetId, lowerCase, datasetId),
        service.findDatasetIdsByIdentifier(
            List.of(
                identifier,
                lowerCase,
                "DUOS-" + dataset.getAlias(),
                " " + identifier,
                identifier.replace("DUOS-", "DUOS-M-"),
                "DUOS-9999999999",
                "DUOS-2147483647",
                "DUOS-2147483648",
                "DUOS-999999",
                "DUOS-000000",
                "DUOS--00001",
                identifier.replace("DUOS-", "DUOS-0"),
                "x")));
    assertEquals(Map.of(), service.findDatasetIdsByIdentifier(List.of("x")));
  }
}
