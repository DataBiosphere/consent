package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Library;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class VisibleDatasetServiceTest extends DAOTestHelper {

  private static final VisibleDatasetRules NO_RULES =
      new VisibleDatasetRules(false, false, false, null);
  private static final VisibleDatasetRules PUBLIC_RULE =
      new VisibleDatasetRules(true, false, false, null);
  private static final VisibleDatasetRules APPROVED_RULE =
      new VisibleDatasetRules(false, true, false, null);
  private static final VisibleDatasetRules OWNED =
      new VisibleDatasetRules(false, false, true, null);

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
        List.of(studyTagged, datasetTagged, stringTagged),
        visible(createUser(), new VisibleDatasetRules(false, false, false, nhgri)));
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
        visible(
            createUser(),
            new VisibleDatasetRules(
                false, false, false, new Library(Set.of(), Set.of("Broad Institute"), null))));
    assertEquals(
        List.of(byId),
        visible(
            createUser(),
            new VisibleDatasetRules(
                false, false, false, new Library(Set.of(), Set.of(), elsewhere))));
    assertEquals(
        List.of(),
        visible(
            createUser(),
            new VisibleDatasetRules(
                false, false, false, new Library(Set.of(), Set.of("", " "), null))));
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
        List.of(shown), visible(createUser(), new VisibleDatasetRules(true, true, false, elwazi)));
    assertEquals(
        List.of(hidden, shown), visible(owner, new VisibleDatasetRules(true, true, false, elwazi)));
  }
}
