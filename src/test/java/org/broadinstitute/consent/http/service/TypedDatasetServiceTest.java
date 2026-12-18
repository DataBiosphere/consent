package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.Dataset;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.service.search.TypedSearchLimits;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchRequestParser;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The {@code datasets} view, from the checked request to the response. */
class TypedDatasetServiceTest extends VisibleDatasetTestHelper {

  private TypedSearchRequestParser parser;
  private TypedSearchAuthorizationService authorizationService;
  private TypedDatasetService service;
  private TypedSearchQueries queries;

  @BeforeEach
  void setUpService() {
    VisibleDatasetService visibleDatasetService = new VisibleDatasetService(jdbi);
    parser = new TypedSearchRequestParser(TypedSearchLimits.DEFAULT);
    authorizationService = new TypedSearchAuthorizationService(visibleDatasetService);
    service =
        new TypedDatasetService(
            jdbi,
            visibleDatasetService,
            new TypedDatasetFilterService(jdbi),
            new TypedSearchTextService(jdbi, new TypedSearchConfiguration()));
    queries = new TypedSearchQueries(jdbi, Duration.ofSeconds(30));
  }

  /** A published dataset with a search document, as the document builder writes the fields. */
  private Integer indexed(Integer studyId, Integer dacId, String name, String accessManagement) {
    Integer datasetId = published(studyId);
    if (dacId != null) {
      executeSql(
          "UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dacId, datasetId));
    }
    executeSql("UPDATE dataset SET name = '%s' WHERE dataset_id = %d".formatted(name, datasetId));
    Dataset dataset = datasetDAO.findDatasetById(datasetId);
    JsonObject document =
        JsonParser.parseString(
                """
                {"datasetName": "%s", "datasetIdentifier": "%s", "accessManagement": "%s",
                 "dacId": %s, "dac": {"dacId": %s, "dacName": "dac", "dacEmail": "dac@example.org"},
                 "createUserDisplayName": "Creator",
                 "study": {"studyId": %s, "studyName": "study", "piName": "PI",
                           "dataCustodianEmail": ["custodian@example.org"]},
                 "dataUse": {"primary": [{"code": "GRU", "description": "General"}],
                             "secondary": []}}
                """
                    .formatted(
                        name,
                        dataset.getDatasetIdentifier(),
                        accessManagement,
                        dacId,
                        dacId,
                        studyId))
            .getAsJsonObject();
    document.addProperty("datasetId", datasetId);
    executeSql(
        "UPDATE dataset_search_document SET document = '%s', access_management = '%s' WHERE dataset_id = %d"
            .formatted(document, accessManagement, datasetId));
    indexText(datasetId);
    return datasetId;
  }

  private JsonObject search(User user, String body) {
    SearchCaller caller = SearchCaller.of(userDAO.findUserById(user.getUserId()));
    TypedSearchRequest request = parser.parse(body.getBytes(StandardCharsets.UTF_8), caller);
    TypedSearchResponse response =
        queries.run(
            budget ->
                service.search(
                    authorizationService.authorize(request, caller, budget::next), budget));
    return GsonUtil.getInstance().toJsonTree(response).getAsJsonObject();
  }

  private static List<Integer> ids(JsonObject response) {
    return response.getAsJsonArray("results").asList().stream()
        .map(row -> row.getAsJsonObject().get("datasetId").getAsInt())
        .toList();
  }

  @Test
  void theLibraryReturnsASortedPageWithItsTotalAndFacets() {
    Integer studyId = study(true);
    Integer apple = indexed(studyId, null, "apple", "open");
    Integer zebra = indexed(studyId, null, "Zebra", "open");
    Integer mango = indexed(studyId, null, "mango", "external");
    published(null);

    JsonObject response =
        search(
            createUser(),
            """
            {"view": "datasets", "scope": {"library": null},
             "sort": {"key": "datasetName", "order": "desc"},
             "page": {"offset": 0, "limit": 2},
             "facets": [{"key": "accessManagement"}]}
            """);

    assertEquals(3, response.get("total").getAsInt());
    assertEquals(List.of(mango, apple), ids(response));
    assertEquals(
        JsonParser.parseString(
            "{\"accessManagement\": [{\"value\": \"open\", \"count\": 2},"
                + " {\"value\": \"external\", \"count\": 1}]}"),
        response.get("facets"));
    assertEquals(
        List.of(zebra),
        ids(
            search(
                createUser(),
                """
                {"view": "datasets", "scope": {"library": null},
                 "sort": {"key": "datasetName", "order": "desc"},
                 "page": {"offset": 2, "limit": 2}}
                """)));
  }

  @Test
  void theSearchTextNarrowsTheRowsTheTotalAndTheFacetsAlike() {
    Integer studyId = study(true);
    Integer apple = indexed(studyId, null, "renal apple", "open");
    Integer mango = indexed(studyId, null, "renal mango", "external");
    indexed(studyId, null, "zebra", "open");
    String body =
        """
        {"view": "datasets", "scope": {"library": null}, "search": "renal",%s
         "sort": {"key": "datasetName", "order": "desc"},
         "page": {"offset": 0, "limit": 1},
         "facets": [{"key": "accessManagement"}]}
        """;

    JsonObject response = search(createUser(), body.formatted(""));

    assertEquals(2, response.get("total").getAsInt());
    assertEquals(List.of(mango), ids(response));
    assertEquals(
        JsonParser.parseString(
            "{\"accessManagement\": [{\"value\": \"external\", \"count\": 1},"
                + " {\"value\": \"open\", \"count\": 1}]}"),
        response.get("facets"));
    JsonObject filtered =
        search(
            createUser(),
            body.formatted(
                " \"filters\": [{\"key\": \"accessManagement\", \"values\": [\"open\"]}],"));
    assertEquals(1, filtered.get("total").getAsInt());
    assertEquals(List.of(apple), ids(filtered));
  }

  @Test
  void textWithNoSearchableWordMatchesNoDataset() {
    indexed(study(true), null, "renal", "open");

    JsonObject response =
        search(
            createUser(),
            "{\"view\": \"datasets\", \"scope\": {\"library\": null}, \"search\": \"&\"}");

    assertEquals(0, response.get("total").getAsInt());
  }

  @Test
  void theFiltersNarrowTheRowsAndTheTotal() {
    Integer studyId = study(true);
    Integer open = indexed(studyId, null, "a", "open");
    indexed(studyId, null, "b", "external");

    JsonObject response =
        search(
            createUser(),
            """
            {"view": "datasets", "scope": {"library": null},
             "filters": [{"key": "accessManagement", "values": ["open"]}]}
            """);

    assertEquals(1, response.get("total").getAsInt());
    assertEquals(List.of(open), ids(response));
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

  @Test
  void theDatasetFiltersComeBeforeTheAssetFilters() {
    Integer moved = study(true);
    Integer stale = indexed(study(true), null, "a", "open");
    executeSql("UPDATE dataset SET study_id = %d WHERE dataset_id = %d".formatted(moved, stale));
    Integer current = indexed(moved, null, "b", "external");
    model(current, "MIT");

    // Only the stale dataset passes the dataset filter; its own document names its former study.
    JsonObject response =
        search(
            createUser(),
            """
            {"view": "datasets", "scope": {"library": null},
             "filters": [{"key": "accessManagement", "values": ["open"]},
                         {"key": "modelLicense", "values": ["mit"]}],
             "facets": [{"key": "accessManagement"}]}
            """);

    assertEquals(0, response.get("total").getAsInt());
    assertEquals(List.of(), ids(response));
    assertEquals(JsonParser.parseString("{\"accessManagement\": []}"), response.get("facets"));
  }

  @Test
  void aDarReviewerReadsOnlyTheDataUseFieldsOfAHiddenDataset() {
    Integer dacId = dac();
    Integer hidden = indexed(study(false), dacId, "hidden", "controlled");
    User researcher = createUser();
    dar(researcher, hidden, true, null);

    JsonObject row =
        search(
                researcher,
                "{\"view\": \"datasets\", \"scope\": {\"datasetIds\": [%d]}}".formatted(hidden))
            .getAsJsonArray("results")
            .get(0)
            .getAsJsonObject();

    assertEquals(
        JsonParser.parseString(
            """
            {"datasetId": %d, "dacId": %d, "dac": {"dacId": %d, "dacName": "dac"},
             "dataUse": {"primary": [{"code": "GRU", "description": "General"}],
                         "secondary": []}}
            """
                .formatted(hidden, dacId, dacId)),
        row);
  }

  @Test
  void theDacTableLeavesOutThePersonalFieldsOfAMemberRow() {
    Integer chaired = dac();
    Integer membered = dac();
    Integer chairRow = indexed(study(true), chaired, "chair", "open");
    Integer memberRow = indexed(study(true), membered, "member", "open");
    User user = createUserWithRoleInDac(UserRoles.CHAIRPERSON.getRoleId(), chaired);
    dacDAO.addDacMember(UserRoles.MEMBER.getRoleId(), user.getUserId(), membered, user.getUserId());

    JsonObject response =
        search(
            user,
            "{\"view\": \"datasets\", \"scope\": {\"dacIds\": [%d, %d]}}"
                .formatted(chaired, membered));

    assertEquals(List.of(chairRow, memberRow), ids(response));
    JsonObject chair = response.getAsJsonArray("results").get(0).getAsJsonObject();
    JsonObject member = response.getAsJsonArray("results").get(1).getAsJsonObject();
    assertEquals("PI", chair.getAsJsonObject("study").get("piName").getAsString());
    assertEquals("dac@example.org", chair.getAsJsonObject("dac").get("dacEmail").getAsString());
    assertEquals(false, member.getAsJsonObject("study").has("piName"));
    assertEquals(false, member.getAsJsonObject("dac").has("dacEmail"));
    assertEquals(false, member.has("createUserDisplayName"));
  }

  @Test
  void aSearchMatchesAMemberRowOnlyOnItsNonPersonalFields() {
    Integer chaired = dac();
    Integer membered = dac();
    Integer chairRow = indexed(study(true), chaired, "chair", "open");
    Integer memberRow = indexed(study(true), membered, "member", "open");
    User user = createUserWithRoleInDac(UserRoles.CHAIRPERSON.getRoleId(), chaired);
    dacDAO.addDacMember(UserRoles.MEMBER.getRoleId(), user.getUserId(), membered, user.getUserId());
    String body =
        """
        {"view": "datasets", "scope": {"dacIds": %s}, "projection": "dacTable",
         "search": "%s", "facets": [{"key": "accessManagement"}]}
        """;
    List<Integer> both = List.of(chaired, membered);

    assertEquals(List.of(chairRow, memberRow), ids(search(user, body.formatted(both, "dac"))));
    assertEquals(
        search(user, body.formatted(both, "chair")),
        search(user, body.formatted(both, "custodian@example.org")));
  }

  @Test
  void theMemberLimitOnSearchAppliesOnlyToTheDacTableProjection() {
    Integer membered = dac();
    Integer memberRow = indexed(study(false), membered, "member", "controlled");
    User user = createUser();
    dacDAO.addDacMember(UserRoles.MEMBER.getRoleId(), user.getUserId(), membered, user.getUserId());
    String body =
        "{\"view\": \"datasets\", \"scope\": {\"dacIds\": [%d]}, \"projection\": \"dataUse\","
            + " \"search\": \"%s\"}";

    assertEquals(
        List.of(memberRow), ids(search(user, body.formatted(membered, "custodian@example.org"))));
    assertEquals(List.of(), ids(search(user, body.formatted(membered, "nobody@example.org"))));
  }

  @Test
  void aSearchMatchesADarReviewerRowOnlyOnItsDataUseFields() {
    Integer hidden = indexed(study(false), dac(), "hidden", "controlled");
    User researcher = createUser();
    dar(researcher, hidden, true, null);
    String body = "{\"view\": \"datasets\", \"scope\": {\"datasetIds\": [%d]}, \"search\": \"%s\"}";

    assertEquals(0, search(researcher, body.formatted(hidden, "hidden")).get("total").getAsInt());
    assertEquals(List.of(hidden), ids(search(researcher, body.formatted(hidden, "GRU"))));
  }

  @Test
  void theDatasetPageReadsTheDetailOfOneIdentifier() {
    Integer datasetId = indexed(study(true), null, "page", "open");
    String identifier = datasetDAO.findDatasetById(datasetId).getDatasetIdentifier();

    JsonObject response =
        search(
            createUser(),
            """
            {"view": "datasets", "scope": {"datasetIdentifiers": ["%s"]}, "projection": "detail"}
            """
                .formatted(identifier.toLowerCase()));

    JsonObject row = response.getAsJsonArray("results").get(0).getAsJsonObject();
    assertEquals(identifier, row.get("datasetIdentifier").getAsString());
    assertEquals("PI", row.getAsJsonObject("study").get("piName").getAsString());
  }

  @Test
  void theStudyPageShowsACreatorTheirDatasetOfAHiddenStudy() {
    User creator = createUser();
    Integer studyId = study(false);
    indexed(studyId, null, "other", "open");
    Integer theirs = dataset(studyId, creator);
    publish(theirs);
    executeSql(
        "UPDATE dataset_search_document SET document = '{\"datasetId\": %d}' WHERE dataset_id = %d"
            .formatted(theirs, theirs));

    JsonObject response =
        search(
            creator,
            "{\"view\": \"datasets\", \"scope\": {\"studyId\": %d}, \"projection\": \"selection\"}"
                .formatted(studyId));

    assertEquals(List.of(theirs), ids(response));
    assertEquals(
        JsonParser.parseString("{\"datasetId\": %d}".formatted(theirs)),
        response.getAsJsonArray("results").get(0));
  }

  @Test
  void aPageLimitOfZeroReturnsTheTotalWithoutRows() {
    indexed(study(true), null, "a", "open");

    JsonObject response =
        search(
            createUser(),
            "{\"view\": \"datasets\", \"scope\": {\"library\": null}, \"page\": {\"limit\": 0}}");

    assertEquals(1, response.get("total").getAsInt());
    assertEquals(0, response.getAsJsonArray("results").size());
  }

  @Test
  void anUnpublishedTargetIsNotFound() {
    Integer unpublished = dataset(study(true), owner);

    TypedSearchException e =
        assertThrows(
            TypedSearchException.class,
            () ->
                search(
                    owner,
                    "{\"view\": \"datasets\", \"scope\": {\"datasetIds\": [%d]}}"
                        .formatted(unpublished)));

    assertEquals(404, e.status());
  }
}
