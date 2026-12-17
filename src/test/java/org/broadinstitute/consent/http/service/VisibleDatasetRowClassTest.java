package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.DatasetProjection;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.SearchScope;
import org.broadinstitute.consent.http.service.search.SearchView;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The row class of each visible row comes from the grants that show it. */
class VisibleDatasetRowClassTest extends VisibleDatasetTestHelper {

  private VisibleDatasetService service;

  @BeforeEach
  void setUpService() {
    service = new VisibleDatasetService(jdbi);
  }

  private Map<Integer, DatasetRowClass> rowClasses(
      User user, SearchScope scope, DatasetProjection projection, Set<Integer> targets) {
    SearchCaller caller = SearchCaller.of(userDAO.findUserById(user.getUserId()));
    TypedSearchRequest request =
        new TypedSearchRequest(
            SearchView.DATASETS,
            null,
            scope,
            null,
            List.of(),
            List.of(),
            null,
            new TypedSearchRequest.Page(0, 25),
            projection.projectionName());
    AuthorizedSearch search = new AuthorizedSearch(request, caller, targets);
    List<Integer> visible = service.findVisibleDatasetIds(search, SearchView.DATASETS);
    return service.findDatasetRowClasses(search, projection, visible, false);
  }

  private Map<Integer, DatasetRowClass> inLibrary(User user) {
    return rowClasses(user, new SearchScope.Library(null), DatasetProjection.LIBRARY, Set.of());
  }

  private Map<Integer, DatasetRowClass> ownedByMe(User user) {
    return rowClasses(user, new SearchScope.OwnedByMe(), DatasetProjection.SUBMISSION, Set.of());
  }

  private Map<Integer, DatasetRowClass> byIds(User user, Integer... ids) {
    return rowClasses(
        user, new SearchScope.Datasets(List.of(ids)), DatasetProjection.DATA_USE, Set.of(ids));
  }

  @Test
  void aPublicRowIsFull() {
    Integer publicId = published(study(true));

    assertEquals(Map.of(publicId, DatasetRowClass.FULL), inLibrary(createUser()));
  }

  @Test
  void theCreatorOfADatasetOfAPrivateStudyDoesNotSeeItsAssets() {
    User creator = createUser();
    Integer theirs = dataset(study(false), creator);
    publish(theirs);

    assertEquals(Map.of(theirs, DatasetRowClass.DATASET_CREATOR_ONLY), inLibrary(creator));
    assertEquals(Map.of(theirs, DatasetRowClass.FULL), inLibrary(owner));
  }

  @Test
  void ownedByMeShowsTheAssetsOfAPrivateStudyOnlyToAPrivilegedCallerOrItsOwner() {
    User researcher = createUser();
    User submitter = createUserWithRole(UserRoles.DATASUBMITTER.getRoleId());
    Integer researchers = dataset(study(false), researcher);
    Integer submitters = dataset(study(false), submitter);
    publish(researchers);
    publish(submitters);

    assertEquals(Map.of(researchers, DatasetRowClass.DATASET_CREATOR_ONLY), ownedByMe(researcher));
    assertEquals(Map.of(submitters, DatasetRowClass.FULL), ownedByMe(submitter));
  }

  @Test
  void aCustodianOfAPrivateStudyReadsTheFullRow() {
    User custodian = createUser();
    Integer studyId = study(false);
    studyProperty(studyId, "dataCustodianEmail", "[\"%s\"]".formatted(custodian.getEmail()));
    Integer datasetId = published(studyId);

    assertEquals(Map.of(datasetId, DatasetRowClass.FULL), inLibrary(custodian));
  }

  @Test
  void aSubmittedDarAloneShowsTheDataUseFieldsOnly() {
    Integer hidden = published(study(false));
    User researcher = createUser();
    dar(researcher, hidden, true, null);
    User creator = createUser();
    Integer created = dataset(study(false), creator);
    publish(created);
    dar(creator, created, true, null);

    assertEquals(Map.of(hidden, DatasetRowClass.SUBMITTED_DAR_ONLY), byIds(researcher, hidden));
    assertEquals(Map.of(created, DatasetRowClass.DATASET_CREATOR_ONLY), byIds(creator, created));
  }

  @Test
  void aMemberOfTheDacReadsAPrivateRowInTheDatasetScopes() {
    Integer dacId = dac();
    Integer datasetId = publishedInDac(study(false), dacId);
    User member = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dacId);
    dar(member, datasetId, true, null);

    assertEquals(Map.of(datasetId, DatasetRowClass.FULL), byIds(member, datasetId));
  }

  @Test
  void theDacTableLeavesOutThePersonalFieldsOfAMemberRow() {
    Integer chaired = dac();
    Integer membered = dac();
    Integer chairRow = publishedInDac(study(true), chaired);
    Integer memberRow = publishedInDac(study(true), membered);
    User user = createUserWithRoleInDac(UserRoles.CHAIRPERSON.getRoleId(), chaired);
    dacDAO.addDacMember(UserRoles.MEMBER.getRoleId(), user.getUserId(), membered, user.getUserId());

    assertEquals(
        Map.of(chairRow, DatasetRowClass.FULL, memberRow, DatasetRowClass.DAC_MEMBER_ONLY),
        rowClasses(
            user,
            new SearchScope.Dacs(List.of(chaired, membered)),
            DatasetProjection.DAC_TABLE,
            Set.of()));
  }

  @Test
  void aMemberReadsTheDacTableRowOfAPrivateStudyInTheirDac() {
    Integer dacId = dac();
    Integer datasetId = publishedInDac(study(false), dacId);
    User member = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dacId);

    assertEquals(
        Map.of(datasetId, DatasetRowClass.DAC_MEMBER_ONLY),
        rowClasses(
            member, new SearchScope.Dacs(List.of(dacId)), DatasetProjection.DAC_TABLE, Set.of()));
  }

  @Test
  void aScopeThatNeedsAStudyLeavesOutADatasetWithoutOne() {
    Integer withStudy = published(study(true));
    Integer withoutStudy = published(null);
    SearchCaller caller = SearchCaller.of(userDAO.findUserById(owner.getUserId()));
    TypedSearchRequest request =
        new TypedSearchRequest(
            SearchView.DATASETS,
            null,
            new SearchScope.Library(null),
            null,
            List.of(),
            List.of(),
            null,
            new TypedSearchRequest.Page(0, 25),
            DatasetProjection.LIBRARY.projectionName());
    AuthorizedSearch search = new AuthorizedSearch(request, caller, Set.of());
    List<Integer> both = List.of(withStudy, withoutStudy);

    assertEquals(
        List.of(withStudy),
        List.copyOf(
            service.findDatasetRowClasses(search, DatasetProjection.LIBRARY, both, true).keySet()));
    assertEquals(
        both,
        List.copyOf(
            service
                .findDatasetRowClasses(search, DatasetProjection.LIBRARY, both, false)
                .keySet()));
  }
}
