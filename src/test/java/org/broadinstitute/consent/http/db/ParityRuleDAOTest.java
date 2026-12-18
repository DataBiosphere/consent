package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.broadinstitute.consent.http.enumeration.AssetType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.AssetIdentifier;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.VisibleDatasetService;
import org.broadinstitute.consent.http.service.search.parity.ParityRuleService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The queries of the parity rules, through the {@code RuleContext} that wraps them. */
class ParityRuleDAOTest extends DAOTestHelper {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private ParityRuleService rules;
  private User owner;

  @BeforeEach
  void setUpRules() {
    rules = new ParityRuleService(jdbi, new VisibleDatasetService(jdbi));
    owner = createUser();
  }

  private static SearchCaller caller(User user, UserRoles role) {
    return new SearchCaller(
        user.getUserId(), user.getEmail(), Set.of(role), Set.of(), Set.of(), null);
  }

  private static SearchCaller researcher(User user) {
    return caller(user, UserRoles.RESEARCHER);
  }

  private static JsonNode json(String s) throws Exception {
    return MAPPER.readTree(s);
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

  private Integer published(Integer studyId, User creator) {
    Integer datasetId =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(), creator.getUserId(), null, null, null);
    if (studyId != null) {
      datasetDAO.updateStudyId(datasetId, studyId);
    }
    executeSql(
        "INSERT INTO dataset_search_document (dataset_id, document) VALUES (%d, '{}')"
            .formatted(datasetId));
    return datasetId;
  }

  private void submittedDar(User researcher, Integer datasetId) {
    Integer collectionId =
        darCollectionDAO.insertDarCollection(uniqueDarCode(), researcher.getUserId());
    String referenceId = UUID.randomUUID().toString();
    DataAccessRequestData data = new DataAccessRequestData();
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, researcher.getUserId(), data, null);
    dataAccessRequestDAO.insertDARDatasetRelation(referenceId, datasetId);
  }

  private void custodian(Integer studyId, User user) {
    studyDAO.insertStudyProperty(
        studyId, "dataCustodianEmail", "Json", "[\"%s\"]".formatted(user.getEmail()));
  }

  @Test
  void nonPublicStudiesWithGrant() {
    User caller = createUser();
    Integer ownStudy = published(study(false, caller), owner);
    Integer publicStudy = published(study(true, caller), owner);
    Integer hidden = published(study(false, owner), owner);
    Integer created = published(study(false, owner), caller);
    Integer requested = published(study(false, owner), owner);
    submittedDar(caller, requested);
    Integer keptStudy = study(false, owner);
    custodian(keptStudy, caller);
    Integer kept = published(keptStudy, owner);
    List<Integer> all = List.of(ownStudy, publicStudy, hidden, created, requested, kept);

    assertEquals(
        Set.of(ownStudy, created, requested, kept),
        rules.nonPublicStudiesWithGrant(researcher(caller), all));
    // A role that sees every study holds no grant.
    assertEquals(
        Set.of(), rules.nonPublicStudiesWithGrant(caller(createUser(), UserRoles.ADMIN), all));
  }

  @Test
  void datasetsOfCustodianOrCreator() {
    User caller = createUser();
    Integer kept = study(true, owner);
    custodian(kept, caller);
    Integer keptDataset = published(kept, owner);
    Integer createdStudy = published(study(true, caller), owner);
    Integer createdDataset = published(study(true, owner), caller);
    Integer other = published(study(false, owner), owner);

    assertEquals(
        Set.of(keptDataset, createdStudy, createdDataset),
        rules.datasetsOfCustodianOrCreator(
            researcher(caller), List.of(keptDataset, createdStudy, createdDataset, other)));
  }

  @Test
  void submissionTotalOnlyAsCustodian() {
    User caller = createUser();
    Integer kept = study(false, owner);
    custodian(kept, caller);
    published(kept, owner);
    published(kept, owner);
    published(study(true, caller), owner);
    // A study the caller keeps and also has a dataset in: its study counts on the ES side too.
    Integer shared = study(false, owner);
    custodian(shared, caller);
    published(shared, caller);
    published(shared, owner);

    // Two datasets and their study, and the one dataset of the shared study the caller did not
    // create.
    assertEquals(4, rules.submissionTotalOnlyAsCustodian(researcher(caller)));
    assertEquals(0, rules.submissionTotalOnlyAsCustodian(researcher(createUser())));
  }

  @Test
  void isNonPublicWithoutGrant() throws Exception {
    User caller = createUser();
    Integer hiddenStudy = study(false, owner);
    Integer hidden = published(hiddenStudy, owner);
    Integer ownStudy = study(false, caller);
    published(ownStudy, owner);
    Integer publicStudy = study(true, owner);
    Integer shown = published(publicStudy, owner);
    SearchCaller c = researcher(caller);

    assertTrue(
        rules.isNonPublicWithoutGrant(
            c, "datasets", null, json("{\"studyId\":" + hiddenStudy + "}")));
    assertFalse(
        rules.isNonPublicWithoutGrant(c, "datasets", null, json("{\"studyId\":" + ownStudy + "}")));
    assertFalse(
        rules.isNonPublicWithoutGrant(
            c, "datasets", null, json("{\"studyId\":" + publicStudy + "}")));
    assertFalse(rules.isNonPublicWithoutGrant(c, "datasets", null, json("{\"studyId\":999999}")));
    assertTrue(
        rules.isNonPublicWithoutGrant(
            c, "datasets", null, json("{\"datasetIds\":[%d,%d]}".formatted(hidden, shown))));
    assertFalse(
        rules.isNonPublicWithoutGrant(
            c, "datasets", null, json("{\"datasetIds\":[%d]}".formatted(shown))));
    assertFalse(
        rules.isNonPublicWithoutGrant(
            c, "datasets", null, json("{\"datasetIdentifiers\":[\"DUOS-999999\"]}")));
    String hiddenIdentifier = AssetIdentifier.format(AssetType.DATASET, datasetAlias(hidden));
    assertTrue(
        rules.isNonPublicWithoutGrant(
            c,
            "datasets",
            null,
            json("{\"datasetIdentifiers\":[\"%s\"]}".formatted(hiddenIdentifier))));
    assertFalse(rules.isNonPublicWithoutGrant(c, "datasets", null, json("{\"library\":null}")));
  }

  @Test
  void theDarGrantOfADatasetScopeNeedsTheDataUseProjection() throws Exception {
    User caller = createUser();
    Integer requested = published(study(false, owner), owner);
    submittedDar(caller, requested);
    JsonNode scope = json("{\"datasetIds\":[%d]}".formatted(requested));
    SearchCaller c = researcher(caller);

    // Without a projection, the typed search takes dataUse, the default of the dataset scope.
    assertFalse(rules.isNonPublicWithoutGrant(c, "datasets", null, scope));
    assertTrue(rules.isNonPublicWithoutGrant(c, "datasets", "detail", scope));
    assertTrue(rules.isNonPublicWithoutGrant(c, "studies", "dataUse", scope));
    assertFalse(rules.isNonPublicWithoutGrant(c, "datasets", "dataUse", scope));
  }

  @Test
  void theGrantsOfALibraryRequestFollowItsView() throws Exception {
    User caller = createUser();
    Integer created = published(study(false, owner), caller);
    Integer requested = published(study(false, owner), owner);
    submittedDar(caller, requested);
    Integer ownStudy = published(study(false, caller), owner);
    List<Integer> all = List.of(created, requested, ownStudy);
    SearchCaller c = researcher(caller);

    // The library scope applies no submitted DAR grant. The datasets view applies the creator
    // grant; the studies view does not.
    assertEquals(
        Set.of(created, ownStudy),
        rules.nonPublicStudiesWithGrant(
            c, json("{\"view\":\"datasets\",\"scope\":{\"library\":null}}"), all));
    assertEquals(
        Set.of(ownStudy),
        rules.nonPublicStudiesWithGrant(
            c, json("{\"view\":\"studies\",\"scope\":{\"library\":null}}"), all));
  }

  @Test
  void aRequestThatTheTypedSearchRefusesGivesNoGrant() throws Exception {
    User caller = createUser();
    Integer ownStudy = published(study(false, caller), owner);

    assertEquals(
        Set.of(),
        rules.nonPublicStudiesWithGrant(
            researcher(caller), json("{\"view\":\"nope\"}"), List.of(ownStudy)));
  }

  @Test
  void publishedDatasetsOfStudies() {
    Integer studyId = study(true, owner);
    Integer first = published(studyId, owner);
    Integer second = published(studyId, owner);
    Integer unpublished =
        datasetDAO.insertDataset(
            "dataset " + UUID.randomUUID(), owner.getUserId(), null, null, null);
    datasetDAO.updateStudyId(unpublished, studyId);
    Integer empty = study(true, owner);

    assertEquals(
        Map.of(studyId, Set.of(first, second), empty, Set.of()),
        rules.publishedDatasetsOfStudies(List.of(studyId, empty)));
  }
}
