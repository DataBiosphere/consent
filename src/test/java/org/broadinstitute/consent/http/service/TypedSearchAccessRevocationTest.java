package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.CountsTotal;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.SearchScope;
import org.broadinstitute.consent.http.service.search.SearchView;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Negative cases of the access contract (docs/plans/es-access-contract.md, decision 1, and section
 * A) for the typed search views: a dataset that the caller may not read is absent from the rows,
 * the total, the facets, the filters and the order, and a change of access has effect on the next
 * request after it commits.
 */
class TypedSearchAccessRevocationTest extends VisibleDatasetTestHelper {

  private static final String LIBRARY_PAGE =
      """
      {"view": "datasets", "scope": {"library": null},
       "filters": [{"key": "accessManagement", "values": ["open", "external"]}],
       "facets": [{"key": "accessManagement"}, {"key": "dac"}],
       "sort": {"key": "datasetName", "order": "desc"},
       "page": {"offset": 0, "limit": 1}}
      """;

  private TypedSearchService service;
  private VisibleDatasetService visibleDatasetService;
  private User researcher;

  @BeforeEach
  void setUpService() {
    visibleDatasetService = new VisibleDatasetService(jdbi);
    service =
        new TypedSearchService(
            new TypedSearchAuthorizationService(visibleDatasetService),
            new TypedDatasetService(
                jdbi,
                visibleDatasetService,
                new TypedDatasetFilterService(jdbi),
                new TypedSearchTextService(jdbi, new TypedSearchConfiguration())),
            new TypedSearchQueries(jdbi, Duration.ofSeconds(30)),
            new TypedSearchConfiguration());
    researcher = createUserWithRole(UserRoles.RESEARCHER.getRoleId());
  }

  /** A published dataset with the search fields that the filters, facets and sorts read. */
  private Integer indexed(Integer studyId, Integer dacId, String name, String access) {
    Integer datasetId = published(studyId);
    executeSql(
        "UPDATE dataset SET name = '%s', dac_id = %s WHERE dataset_id = %d"
            .formatted(name, dacId, datasetId));
    executeSql(
        """
        UPDATE dataset_search_document
        SET document = '{"datasetId": %d, "datasetName": "%s", "study": {"studyId": %d},
                         "dataUse": {"primary": [], "secondary": []}}',
            access_management = '%s', dac_id = %s
        WHERE dataset_id = %d
        """
            .formatted(datasetId, name, studyId, access, dacId, datasetId));
    indexText(datasetId);
    return datasetId;
  }

  private JsonObject search(User user, String body) {
    TypedSearchResponse response =
        service.search(
            userDAO.findUserById(user.getUserId()), body.getBytes(StandardCharsets.UTF_8));
    return GsonUtil.getInstance().toJsonTree(response).getAsJsonObject();
  }

  private void model(Integer datasetId, String license) {
    executeSql(
        """
        UPDATE dataset_search_document
        SET document = jsonb_set(document, '{study,assets}',
                                 '{"models": [{"modelId": 1, "license": "%s"}]}')
        WHERE dataset_id = %d
        """
            .formatted(license, datasetId));
  }

  private int searchStatus(User user, String body) {
    try {
      search(user, body);
      return 200;
    } catch (TypedSearchException e) {
      return e.status();
    }
  }

  private static String byIds(Integer... ids) {
    return "{\"view\": \"datasets\", \"scope\": {\"datasetIds\": %s}}".formatted(List.of(ids));
  }

  private static List<Integer> ids(JsonObject response) {
    return response.getAsJsonArray("results").asList().stream()
        .map(row -> row.getAsJsonObject().get("datasetId").getAsInt())
        .toList();
  }

  @Test
  void aHiddenDatasetChangesNoPartOfTheResponse() {
    Integer dacId = dac();
    indexed(study(true), dacId, "a", "open");
    indexed(study(true), null, "b", "external");
    Integer hidden = indexed(study(false), dacId, "z", "open");

    JsonObject withHidden = search(researcher, LIBRARY_PAGE);
    executeSql("DELETE FROM dataset WHERE dataset_id = " + hidden);
    JsonObject withoutHidden = search(researcher, LIBRARY_PAGE);

    assertEquals(withoutHidden, withHidden);
    assertEquals(2, withHidden.get("total").getAsInt());
  }

  @Test
  void aHiddenDatasetChangesNoPartOfATextSearch() {
    Integer dacId = dac();
    indexed(study(true), dacId, "renal a", "open");
    indexed(study(true), null, "renal b", "external");
    Integer hidden = indexed(study(false), dacId, "renal z", "open");
    String textPage = LIBRARY_PAGE.replace("\"filters\"", "\"search\": \"renal\", \"filters\"");

    JsonObject withHidden = search(researcher, textPage);
    executeSql("DELETE FROM dataset WHERE dataset_id = " + hidden);
    JsonObject withoutHidden = search(researcher, textPage);

    assertEquals(withoutHidden, withHidden);
    assertEquals(2, withHidden.get("total").getAsInt());
  }

  @Test
  void aDatasetRemovedFromTheLibraryLeavesTheNextRequest() {
    Integer studyId = study(true);
    Integer kept = indexed(studyId, null, "a", "open");
    Integer removed = indexed(studyId, null, "b", "open");
    assertEquals(List.of(removed, kept), ids(search(researcher, LIBRARY_PAGE.replace("1}", "9}"))));

    executeSql("DELETE FROM dataset_search_document WHERE dataset_id = " + removed);

    assertEquals(List.of(kept), ids(search(researcher, LIBRARY_PAGE.replace("1}", "9}"))));
    assertEquals(404, searchStatus(researcher, byIds(removed)));
  }

  @Test
  void aStudyThatStopsBeingPublicIsHiddenAtOnce() {
    Integer studyId = study(true);
    Integer datasetId = indexed(studyId, null, "a", "open");
    assertEquals(200, searchStatus(researcher, byIds(datasetId)));

    executeSql("UPDATE study SET public_visibility = false WHERE study_id = " + studyId);

    assertEquals(0, search(researcher, LIBRARY_PAGE).get("total").getAsInt());
    assertEquals(404, searchStatus(researcher, byIds(datasetId)));
    assertEquals(1, search(owner, LIBRARY_PAGE).get("total").getAsInt());
  }

  @Test
  void aMemberRemovedFromTheDacLosesItsDatasetsOfAPrivateStudy() {
    Integer dacId = dac();
    Integer datasetId = indexed(study(false), dacId, "a", "open");
    User member = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dacId);
    String dacScope = "{\"view\": \"datasets\", \"scope\": {\"dacIds\": [%d]}}".formatted(dacId);
    assertEquals(List.of(datasetId), ids(search(member, byIds(datasetId))));
    assertEquals(List.of(datasetId), ids(search(member, dacScope)));

    executeSql(
        "DELETE FROM user_role WHERE user_id = %d AND dac_id = %d"
            .formatted(member.getUserId(), dacId));

    assertEquals(404, searchStatus(member, byIds(datasetId)));
    assertEquals(404, searchStatus(member, dacScope));
  }

  @Test
  void aDatasetMovedToAnotherDacLeavesItsFormerMembers() {
    Integer dacId = dac();
    Integer otherDac = dac();
    Integer datasetId = indexed(study(false), dacId, "a", "open");
    User member = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dacId);
    assertEquals(200, searchStatus(member, byIds(datasetId)));

    executeSql(
        "UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(otherDac, datasetId));

    assertEquals(404, searchStatus(member, byIds(datasetId)));
  }

  @Test
  void aChairWhoBecomesAMemberLosesThePersonalFields() {
    Integer dacId = dac();
    Integer studyId = study(true);
    Integer datasetId = indexed(studyId, dacId, "a", "open");
    executeSql(
        """
        UPDATE dataset_search_document
        SET document = document || '{"createUserDisplayName": "Creator"}'
        WHERE dataset_id = %d
        """
            .formatted(datasetId));
    User user = createUserWithRoleInDac(UserRoles.CHAIRPERSON.getRoleId(), dacId);
    Integer stillChaired = dac();
    dacDAO.addDacMember(
        UserRoles.CHAIRPERSON.getRoleId(), user.getUserId(), stillChaired, owner.getUserId());
    String dacTable =
        "{\"view\": \"datasets\", \"scope\": {\"dacIds\": [%d, %d]}, \"projection\": \"dacTable\"}"
            .formatted(dacId, stillChaired);
    JsonElement before = search(user, dacTable).getAsJsonArray("results").get(0);
    assertEquals("Creator", before.getAsJsonObject().get("createUserDisplayName").getAsString());

    executeSql(
        "UPDATE user_role SET role_id = %d WHERE user_id = %d AND dac_id = %d"
            .formatted(UserRoles.MEMBER.getRoleId(), user.getUserId(), dacId));

    JsonObject after = search(user, dacTable).getAsJsonArray("results").get(0).getAsJsonObject();
    assertEquals(datasetId, after.get("datasetId").getAsInt());
    assertEquals(false, after.has("createUserDisplayName"));
  }

  @Test
  void aCustodianWhoseEmailIsRemovedLosesThePrivateStudy() {
    User custodian = createUser();
    Integer studyId = study(false);
    studyProperty(studyId, "dataCustodianEmail", "[\"%s\"]".formatted(custodian.getEmail()));
    Integer datasetId = indexed(studyId, null, "a", "open");
    assertEquals(List.of(datasetId), ids(search(custodian, LIBRARY_PAGE)));

    executeSql(
        "UPDATE study_property SET value = '[]' WHERE study_id = %d AND key = 'dataCustodianEmail'"
            .formatted(studyId));

    assertEquals(List.of(), ids(search(custodian, LIBRARY_PAGE)));
  }

  @Test
  void aCanceledDarTakesAwayTheDataUseOfAHiddenDataset() {
    Integer datasetId = indexed(study(false), null, "a", "open");
    dar(researcher, datasetId, true, null);
    assertEquals(List.of(datasetId), ids(search(researcher, byIds(datasetId))));

    executeSql(
        """
        UPDATE data_access_request SET data = jsonb_set(data, '{status}', '"Canceled"')
        WHERE user_id = %d
        """
            .formatted(researcher.getUserId()));

    assertEquals(404, searchStatus(researcher, byIds(datasetId)));
  }

  @Test
  void anAssetFilterDoesNotReadARowWhoseStudyAssetsAreHidden() {
    User creator = createUser();
    Integer studyId = study(false);
    Integer theirs = dataset(studyId, creator);
    publish(theirs);
    executeSql(
        """
        UPDATE dataset_search_document
        SET document = jsonb_build_object('datasetId', dataset_id, 'study',
            jsonb_build_object('studyId', %d, 'assets',
                '{"models": [{"modelId": 1, "license": "MIT"}]}'::jsonb))
        WHERE dataset_id = %d
        """
            .formatted(studyId, theirs));
    String byLicense =
        """
        {"view": "datasets", "scope": {"library": null},
         "filters": [{"key": "modelLicense", "values": ["MIT"]}]}
        """;
    String unfiltered = "{\"view\": \"datasets\", \"scope\": {\"library\": null}}";

    assertEquals(List.of(theirs), ids(search(creator, unfiltered)));
    assertEquals(List.of(), ids(search(creator, byLicense)));
    assertEquals(List.of(theirs), ids(search(owner, byLicense)));
  }

  @Test
  void theStudyAssetAndCountsViewsDropAStudyThatStopsBeingPublic() {
    Integer studyId = study(true);
    Integer datasetId = indexed(studyId, null, "a", "open");
    assertEquals(1, studies(researcher));
    assertEquals(List.of(datasetId), visible(researcher, SearchView.ASSETS));
    assertEquals(1L, counts(researcher).get(CountsTotal.STUDIES));

    executeSql("UPDATE study SET public_visibility = false WHERE study_id = " + studyId);

    assertEquals(0, studies(researcher));
    assertEquals(List.of(), visible(researcher, SearchView.ASSETS));
    assertEquals(0L, counts(researcher).get(CountsTotal.STUDIES));
    assertEquals(0L, counts(researcher).get(CountsTotal.DATASETS));
  }

  @Test
  void theAssetFiltersNarrowTheRowsButSkipARowThatHidesAssets() {
    Integer mit = indexed(study(true), null, "m", "open");
    model(mit, "MIT");
    model(indexed(study(true), null, "o", "open"), "Apache-2.0");
    User creator = createUser();
    Integer hiddenStudy = study(false);
    Integer theirs = indexed(hiddenStudy, null, "c", "open");
    executeSql(
        "UPDATE dataset SET create_user_id = %d WHERE dataset_id = %d"
            .formatted(creator.getUserId(), theirs));
    model(theirs, "MIT");

    JsonObject response =
        search(
            creator,
            """
            {"view": "datasets", "scope": {"library": null},
             "filters": [{"key": "modelLicense", "values": ["mit"]}],
             "facets": [{"key": "accessManagement"}]}
            """);

    assertEquals(1, response.get("total").getAsInt());
    assertEquals(List.of(mit), ids(response));
    assertEquals(
        JsonParser.parseString("{\"accessManagement\": [{\"value\": \"open\", \"count\": 1}]}"),
        response.get("facets"));
  }

  private AuthorizedSearch librarySearch(User user, SearchView view) {
    TypedSearchRequest request =
        new TypedSearchRequest(
            view,
            null,
            new SearchScope.Library(null),
            null,
            List.of(),
            List.of(),
            null,
            null,
            null);
    return new AuthorizedSearch(
        request, SearchCaller.of(userDAO.findUserById(user.getUserId())), Set.of());
  }

  private List<Integer> visible(User user, SearchView view) {
    return visibleDatasetService.findVisibleDatasetIds(librarySearch(user, view), view);
  }

  private long studies(User user) {
    List<Integer> ids = visible(user, SearchView.STUDIES);
    return new TypedStudyService(jdbi).countStudies(ids, full(ids), DatasetFilters.NONE, List.of());
  }

  private Map<CountsTotal, Long> counts(User user) {
    List<Integer> studyIds = visible(user, SearchView.STUDIES);
    List<Integer> datasetIds = visible(user, SearchView.DATASETS);
    Map<Integer, DatasetRowClass> rowClasses = full(datasetIds);
    rowClasses.putAll(full(studyIds));
    return new TypedCountsService(jdbi, new TypedDatasetFilterService(jdbi))
        .countTotals(studyIds, datasetIds, rowClasses, DatasetFilters.NONE, List.of());
  }

  private static Map<Integer, DatasetRowClass> full(List<Integer> ids) {
    return ids.stream().collect(Collectors.toMap(Function.identity(), id -> DatasetRowClass.FULL));
  }
}
