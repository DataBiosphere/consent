package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.SearchView;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.service.search.TypedSearchLimits;
import org.broadinstitute.consent.http.service.search.TypedSearchRequestParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TypedSearchAuthorizationServiceTest extends VisibleDatasetTestHelper {

  private static final int MISSING_ID = Integer.MAX_VALUE;

  private final TypedSearchRequestParser parser =
      new TypedSearchRequestParser(TypedSearchLimits.DEFAULT);
  private TypedSearchAuthorizationService service;

  @BeforeEach
  void setUpService() {
    service = new TypedSearchAuthorizationService(new VisibleDatasetService(jdbi));
  }

  private AuthorizedSearch authorize(String body, User user) {
    SearchCaller caller = SearchCaller.of(userDAO.findUserById(user.getUserId()));
    return service.authorize(parser.parse(body.getBytes(StandardCharsets.UTF_8), caller), caller);
  }

  private void assertNotFound(String scopeName, String body, User user) {
    TypedSearchException e = assertThrows(TypedSearchException.class, () -> authorize(body, user));
    assertEquals(404, e.status());
    assertEquals("Not found: " + scopeName, e.getMessage());
  }

  private static String dacs(Integer... dacIds) {
    return "{\"view\":\"datasets\",\"scope\":{\"dacIds\":%s}}".formatted(Arrays.toString(dacIds));
  }

  private static String studyBody(String view, Integer studyId) {
    return "{\"view\":\"%s\",\"scope\":{\"studyId\":%d}}".formatted(view, studyId);
  }

  private static String datasetIdsBody(String view, String extra, Integer... datasetIds) {
    return "{\"view\":\"%s\",\"scope\":{\"datasetIds\":%s}%s}"
        .formatted(view, Arrays.toString(datasetIds), extra);
  }

  private static String identifiersBody(String... identifiers) {
    String list =
        Arrays.stream(identifiers).map("\"%s\""::formatted).collect(Collectors.joining(","));
    return "{\"view\":\"datasets\",\"scope\":{\"datasetIdentifiers\":[%s]}}".formatted(list);
  }

  private String identifierOf(Integer datasetId) {
    return datasetDAO.findDatasetById(datasetId).getDatasetIdentifier();
  }

  @Test
  void aScopeWithoutTargetsPasses() {
    authorize(
        "{\"view\":\"datasets\",\"scope\":{\"library\":null}}",
        createUserWithRole(UserRoles.RESEARCHER.getRoleId()));
    authorize(
        "{\"view\":\"datasets\",\"scope\":{\"ownedByMe\":true}}",
        createUserWithRole(UserRoles.DATASUBMITTER.getRoleId()));
  }

  @Test
  void eachDacMustBeADacOfTheCaller() {
    Integer dacA = dac();
    Integer dacB = dac();
    User chairA = createUserWithRoleInDac(UserRoles.CHAIRPERSON.getRoleId(), dacA);
    User memberA = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dacA);
    User chairAMemberB = createUserWithRoleInDac(UserRoles.CHAIRPERSON.getRoleId(), dacA);
    dacDAO.addDacMember(
        UserRoles.MEMBER.getRoleId(), chairAMemberB.getUserId(), dacB, chairAMemberB.getUserId());
    User admin = createUserWithRole(UserRoles.ADMIN.getRoleId());

    authorize(dacs(dacA), chairA);
    authorize(dacs(dacA), memberA);
    authorize(dacs(dacA, dacB), chairAMemberB);
    authorize(dacs(MISSING_ID), admin);
    assertNotFound("dacIds", dacs(dacA, dacB), chairA);
    assertNotFound("dacIds", dacs(dacA, MISSING_ID), chairA);
  }

  @Test
  void aStudyMustExistAndBeVisible() {
    User researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    authorize(studyBody("studies", study(true)), researcher);
    assertNotFound("studyId", studyBody("studies", study(false)), researcher);
    assertNotFound(
        "studyId",
        studyBody("studies", MISSING_ID),
        createUserWithRole(UserRoles.ADMIN.getRoleId()));
  }

  @Test
  void aDatasetCreatorSeesTheirDatasetsButNotTheStudy() {
    User creator = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    Integer studyId = study(false);
    dataset(studyId, creator);

    authorize(studyBody("datasets", studyId), creator);
    assertNotFound("studyId", studyBody("studies", studyId), creator);
  }

  @Test
  void aDatasetCreatorSearchesTheirPublishedDatasetOfAPrivateStudyWithAPublicOne() {
    User creator = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    Integer theirs = dataset(study(false), creator);
    publish(theirs);
    Integer publicDataset = published(study(true));

    assertEquals(
        Set.of(theirs, publicDataset),
        authorize(datasetIdsBody("datasets", "", theirs, publicDataset), creator).datasetIds());
  }

  @Test
  void aMemberLooksUpTheDatasetsOfTheirDacInAPrivateStudy() {
    Integer dacId = dac();
    Integer publicDataset = publishedInDac(study(true), dacId);
    Integer privateDataset = publishedInDac(study(false), dacId);
    User member = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dacId);
    User otherMember = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dac());
    String body = datasetIdsBody("datasets", "", publicDataset, privateDataset);

    assertEquals(Set.of(publicDataset, privateDataset), authorize(body, member).datasetIds());
    assertNotFound("datasetIds", body, otherMember);
  }

  @Test
  void aDatasetWithoutADacGivesNoMemberGrant() {
    User member = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dac());
    Integer publicDataset = published(study(true));
    Integer privateDataset = published(study(false));

    assertEquals(
        Set.of(publicDataset),
        authorize(datasetIdsBody("datasets", "", publicDataset), member).datasetIds());
    assertNotFound("datasetIds", datasetIdsBody("datasets", "", privateDataset), member);
    assertNotFound(
        "datasetIds", datasetIdsBody("datasets", "", publicDataset, privateDataset), member);
  }

  @Test
  void eachDatasetMustExistAndBePublished() {
    User admin = createUserWithRole(UserRoles.ADMIN.getRoleId());
    Integer published = published(study(true));
    Integer unpublished = dataset(study(true), owner);

    assertEquals(
        Set.of(published),
        authorize(datasetIdsBody("datasets", "", published, published), admin).datasetIds());
    assertNotFound("datasetIds", datasetIdsBody("datasets", "", published, unpublished), admin);
    assertNotFound("datasetIds", datasetIdsBody("datasets", "", MISSING_ID), admin);
  }

  @Test
  void aSubmittedDarGrantsTheDataUseProjectionOnly() {
    Integer privateDataset = published(study(false));
    User submitter = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    dar(submitter, privateDataset, true, "Submitted");
    User drafter = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    dar(drafter, privateDataset, false, "Draft");
    User canceler = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    dar(canceler, privateDataset, true, "Canceled");

    assertEquals(
        Set.of(privateDataset),
        authorize(datasetIdsBody("datasets", "", privateDataset), submitter).datasetIds());
    assertNotFound(
        "datasetIds",
        datasetIdsBody("datasets", ",\"projection\":\"detail\"", privateDataset),
        submitter);
    assertNotFound("datasetIds", datasetIdsBody("datasets", "", privateDataset), drafter);
    assertNotFound("datasetIds", datasetIdsBody("datasets", "", privateDataset), canceler);
  }

  @Test
  void aMissingIdentifierStillRunsTheVisibilityQuery() {
    User researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    String hidden = identifierOf(published(study(false)));

    for (String identifier : List.of(hidden, "DUOS-999999", "x")) {
      VisibleDatasetService lookups = spy(new VisibleDatasetService(jdbi));
      service = new TypedSearchAuthorizationService(lookups);

      assertNotFound("datasetIdentifiers", identifiersBody(identifier), researcher);
      verify(lookups).findVisibleDatasetIds(any(AuthorizedSearch.class), eq(SearchView.DATASETS));
    }
  }

  @Test
  void identifiersFollowTheRulesOfDatasetIds() {
    User researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    Integer publicDataset = published(study(true));
    Integer privateDataset = published(study(false));
    String publicIdentifier = identifierOf(publicDataset);
    String lowerCase = publicIdentifier.toLowerCase(Locale.ROOT);

    assertEquals(
        Set.of(publicDataset), authorize(identifiersBody(lowerCase), researcher).datasetIds());
    assertEquals(
        Set.of(publicDataset),
        authorize(identifiersBody(lowerCase, publicIdentifier), researcher).datasetIds());
    assertNotFound(
        "datasetIdentifiers", identifiersBody(publicIdentifier, "DUOS-9999999999"), researcher);
    assertNotFound("datasetIdentifiers", identifiersBody(identifierOf(privateDataset)), researcher);
    assertNotFound("datasetIdentifiers", identifiersBody("DUOS-9999999999"), researcher);
  }

  @Test
  void theBudgetIsSpentBeforeEachQueryOfTheCheck() {
    User researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
    Integer datasetId = published(study(true));
    SearchCaller caller = SearchCaller.of(userDAO.findUserById(researcher.getUserId()));
    AtomicInteger spent = new AtomicInteger();

    for (String body :
        List.of(
            datasetIdsBody("datasets", "", datasetId),
            identifiersBody(identifierOf(datasetId)),
            studyBody("datasets", study(true)))) {
      spent.set(0);
      service.authorize(
          parser.parse(body.getBytes(StandardCharsets.UTF_8), caller),
          caller,
          spent::incrementAndGet);
      assertEquals(body.contains("datasetIdentifiers") ? 2 : 1, spent.get(), body);
    }
  }
}
