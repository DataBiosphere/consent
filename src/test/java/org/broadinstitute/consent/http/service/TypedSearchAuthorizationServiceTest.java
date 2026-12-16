package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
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
}
