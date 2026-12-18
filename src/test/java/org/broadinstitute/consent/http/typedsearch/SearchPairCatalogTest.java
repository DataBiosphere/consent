package org.broadinstitute.consent.http.typedsearch;

import static org.broadinstitute.consent.http.typedsearch.TypedSearchFixtures.fields;
import static org.broadinstitute.consent.http.typedsearch.TypedSearchFixtures.strings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.service.DashboardSearchService;
import org.broadinstitute.consent.http.service.search.parity.ParityRule;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Checks the search pair catalog (design section 9.4): the format of each file, that each pair
 * names a request of its file, and that the typed side of each pair is a valid request for its
 * user.
 */
class SearchPairCatalogTest {

  static final List<String> CALLERS =
      List.of(
          "DAC Datasets",
          "Manage DAC and DAC Profile",
          "Dataset page",
          "DAR review and DUC addendum",
          "Datasets tab",
          "Studies tab",
          "Tab counts",
          "Asset tabs",
          "Option corpus",
          "Facet metadata",
          "Study page grid",
          "Study page, all datasets",
          "Submissions page",
          "Data Library dashboard",
          "Data Submissions dashboard",
          "DAC dashboard",
          "Institution library dashboard");
  private static final Set<String> ENDPOINTS = Set.of("v1", "v2", "dashboard");
  private static final Pattern STATUS = Pattern.compile("\\*\\*Status: (\\w+)");

  private static final Set<String> COMPARES =
      Set.of("ids", "order", "total", "facets", "totals", "counts");
  private static final Set<String> PAIR_FIELDS =
      Set.of(
          "id",
          "caller",
          "user",
          "es",
          "eachSort",
          "browser",
          "typed",
          "dashboard",
          "compare",
          "changes");
  private static final Set<String> USER_FIELDS =
      Set.of("roles", "chairDacIds", "userId", "email", "dacIds", "institutionId");
  private static final Set<String> BROWSER_FIELDS =
      Set.of("assetType", "page", "sort", "rowFilters", "options");
  private static final Map<String, List<String>> SCOPE_FIELDS =
      Map.of(
          "dacIds", List.of("dacId"),
          "studyId", List.of("study.studyId"),
          "datasetIds", List.of("_id", "datasetId"),
          "datasetIdentifiers", List.of("datasetIdentifier"));

  static Stream<SearchPairCatalog.Pair> pairs() throws Exception {
    return SearchPairCatalog.pairs().stream();
  }

  static Stream<SearchPairCatalog.Pair> typedPairs() throws Exception {
    return pairs().filter(p -> p.node().has("typed"));
  }

  static Stream<SearchPairCatalog.Pair> dashboardPairs() throws Exception {
    return pairs().filter(p -> p.node().has("dashboard"));
  }

  @Test
  void eachFileHasRequestsThatItsPairsUse() throws Exception {
    Map<String, JsonNode> files = SearchPairCatalog.files();
    assertFalse(files.isEmpty());
    Set<String> names = new HashSet<>();
    for (Map.Entry<String, JsonNode> file : files.entrySet()) {
      List<String> errors = new ArrayList<>();
      JsonNode root = file.getValue();
      fields(root, Set.of("requests", "pairs"), Set.of("requests", "pairs"), "file", errors);
      Set<String> used = new HashSet<>();
      root.path("pairs").forEach(p -> used.add(p.path("es").asText()));
      for (JsonNode pair : root.path("pairs")) {
        boolean ownSort = pair.path("typed").has("sort") || pair.path("browser").has("sort");
        if (pair.has("eachSort")
            && (ownSort
                || !pair.get("eachSort").isArray()
                || !pair.has("browser")
                || !strings(pair.path("compare")).contains("order"))) {
          errors.add(
              pair.path("id").asText()
                  + ": eachSort is a list, compares order, and sets the typed and browser sort");
        }
      }
      for (Map.Entry<String, JsonNode> request : root.path("requests").properties()) {
        String where = "request " + request.getKey();
        JsonNode node = request.getValue();
        fields(
            node,
            Set.of("endpoint", "source", "body"),
            Set.of("endpoint", "source", "body"),
            where,
            errors);
        if (!ENDPOINTS.contains(node.path("endpoint").asText())) {
          errors.add(where + " has an unknown endpoint");
        }
        if (node.path("source").asText().isBlank() || !node.path("body").isObject()) {
          errors.add(where + " needs a source and an object body");
        }
        if (!used.contains(request.getKey())) {
          errors.add(where + " is not used by a pair of its file");
        }
        if (!names.add(request.getKey())) {
          errors.add(where + " has the name of a request in another file");
        }
      }
      assertEquals(List.of(), errors, file.getKey());
    }
  }

  @Test
  void everyChangeNamesAKnownRule() throws Exception {
    List<String> errors = new ArrayList<>();
    for (SearchPairCatalog.Pair pair : pairs().toList()) {
      for (JsonNode change : pair.node().path("changes")) {
        JsonNode rule = change.path("rule");
        try {
          assertTrue(rule.isTextual());
          ParityRule.fromName(rule.asText());
        } catch (AssertionError | IllegalArgumentException e) {
          errors.add(pair + ": " + change.path("expect").asText());
        }
      }
    }
    assertEquals(List.of(), errors);
  }

  @Test
  void ruleNamesAreKebabCase() {
    assertEquals(ParityRule.ES_HIT_CAP, ParityRule.fromName("es-hit-cap"));
    assertThrows(IllegalArgumentException.class, () -> ParityRule.fromName("ES_HIT_CAP"));
  }

  @Test
  void pairIdsAreUnique() throws Exception {
    List<String> ids = pairs().map(SearchPairCatalog.Pair::id).toList();
    assertEquals(ids.size(), new HashSet<>(ids).size(), "duplicate pair ids");
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("pairs")
  void pairHasTheFormat(SearchPairCatalog.Pair pair) throws Exception {
    JsonNode node = pair.node();
    List<String> errors = new ArrayList<>();
    fields(node, PAIR_FIELDS, Set.of("id", "caller", "user", "es", "compare"), "pair", errors);
    fields(node.path("user"), USER_FIELDS, Set.of("roles"), "user", errors);
    if (node.has("browser")) {
      fields(node.get("browser"), BROWSER_FIELDS, Set.of(), "browser", errors);
    }
    Set<String> roles = TypedSearchFixtures.roles(node);
    Set<String> known =
        Arrays.stream(UserRoles.values()).map(Enum::name).collect(Collectors.toSet());
    if (roles.isEmpty() || !known.containsAll(roles)) {
      errors.add("user.roles must be UserRoles names");
    }
    Set<String> chairDacIds = TypedSearchFixtures.chairDacIds(node);
    if (roles.contains(UserRoles.CHAIRPERSON.name()) != (chairDacIds != null)
        || (chairDacIds != null
            && node.path("user").has("dacIds")
            && !strings(node.path("user").path("dacIds")).containsAll(chairDacIds))) {
      errors.add("a Chairperson, and only a Chairperson, has chairDacIds within dacIds");
    }
    if (!CALLERS.contains(node.path("caller").asText())) {
      errors.add("unknown caller: " + node.path("caller").asText());
    }
    if (pair.request() == null) {
      errors.add("es names no request of the file: " + node.path("es").asText());
    }
    Set<String> compare = strings(node.path("compare"));
    if (compare.isEmpty() || !COMPARES.containsAll(compare)) {
      errors.add("compare must be one or more of " + COMPARES);
    }
    if (node.has("typed") == node.has("dashboard")) {
      errors.add("a pair needs typed or dashboard, not both");
    }
    if (node.has("eachSort") && (!node.has("typed") || node.path("eachSort").isEmpty())) {
      errors.add("eachSort needs a typed request and one or more keys");
    }
    if (node.has("dashboard") != compare.contains("counts")
        || (node.has("dashboard") && compare.size() != 1)) {
      errors.add("a dashboard pair, and only a dashboard pair, compares counts");
    }
    JsonNode typed = node.path("typed");
    String facetCompare = "counts".equals(typed.path("view").asText()) ? "totals" : "facets";
    if (typed.has("facets") && !compare.contains(facetCompare)) {
      errors.add("a pair that asks for facets compares them");
    }
    boolean esSorts =
        (pair.request() != null && orders(pair.request().path("body")))
            || node.path("browser").has("sort");
    if (typed.has("sort") && esSorts && !compare.contains("order")) {
      errors.add("a pair that sorts compares the order");
    }
    boolean dashboardRequest =
        pair.request() != null && "dashboard".equals(pair.request().path("endpoint").asText());
    if (node.has("dashboard") != dashboardRequest) {
      errors.add("a dashboard pair, and only a dashboard pair, names a dashboard request");
    }
    if (node.has("changes") && (!node.get("changes").isArray() || node.get("changes").isEmpty())) {
      errors.add("changes must be a list of one or more changes");
    }
    for (JsonNode change : node.path("changes")) {
      Set<String> changeFields = Set.of("source", "expect", "status", "rule");
      fields(change, changeFields, changeFields, "change", errors);
      checkChangeSource(change, errors);
    }
    assertEquals(List.of(), errors, pair.toString());
  }

  /** The source names an existing section of a design document whose status the change gives. */
  private static void checkChangeSource(JsonNode change, List<String> errors) throws Exception {
    String[] source = change.path("source").asText().split("#", 2);
    Path path = Path.of(System.getProperty("basedir", "."), source[0]);
    if (!source[0].startsWith("docs/plans/") || !Files.isRegularFile(path)) {
      errors.add("change source is not a design document: " + source[0]);
      return;
    }
    String document = Files.readString(path);
    Matcher status = STATUS.matcher(document);
    if (!status.find()) {
      errors.add("design document has no Status line: " + source[0]);
      return;
    }
    String expected = changeStatus(status.group(1));
    if (expected == null) {
      errors.add("design document status is neither decided nor proposal: " + source[0]);
    } else if (!expected.equals(change.path("status").asText())) {
      errors.add("change status must be " + expected + " for " + source[0]);
    }
    if (source.length != 2 || !anchors(document).contains(source[1])) {
      errors.add("change source names no section: " + change.path("source").asText());
    }
  }

  /** The change status for a design document's status, or null for any other document status. */
  private static String changeStatus(String documentStatus) {
    return switch (documentStatus) {
      case "decided" -> "decided";
      case "proposal" -> "proposed";
      default -> null;
    };
  }

  @ParameterizedTest
  @CsvSource(
      value = {"decided,decided", "proposal,proposed", "superseded,", "rejected,"},
      nullValues = "")
  void aChangeStatusFollowsTheDocumentStatus(String documentStatus, String changeStatus) {
    assertEquals(changeStatus, changeStatus(documentStatus));
  }

  private static Set<String> anchors(String document) {
    Set<String> anchors = new HashSet<>();
    Map<String, Integer> seen = new HashMap<>();
    boolean fenced = false;
    for (String line : document.lines().toList()) {
      if (line.startsWith("```")) {
        fenced = !fenced;
      } else if (!fenced && line.startsWith("#")) {
        String anchor =
            line.replaceFirst("^#+\\s*", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9 _-]", "")
                .replace(' ', '-');
        int before = seen.merge(anchor, 1, Integer::sum) - 1;
        anchors.add(before == 0 ? anchor : anchor + "-" + before);
      }
    }
    return anchors;
  }

  /** The ES body orders its hits or buckets: a sort, a bucket order, or a composite source. */
  private static boolean orders(JsonNode body) {
    if (body.has("sort") || body.has("order") || body.has("composite")) {
      return true;
    }
    for (JsonNode child : body) {
      if (orders(child)) {
        return true;
      }
    }
    return false;
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("typedPairs")
  void typedRequestIsValidForItsUser(SearchPairCatalog.Pair pair) throws Exception {
    List<String> shape = new ArrayList<>();
    List<String> access = new ArrayList<>();
    TypedSearchRequestCheck.checkRequest(
        pair.typed(),
        TypedSearchFixtures.roles(pair.node()),
        TypedSearchFixtures.chairDacIds(pair.node()),
        shape,
        access);
    assertEquals(List.of(), access, pair + ": access");
    assertEquals(List.of(), shape, pair + ": request");
  }

  /**
   * The typed scope names the ids that the ES body asks for, only DACs of the user, and for
   * ownedByMe the id and email of the user.
   */
  @ParameterizedTest(name = "{0}")
  @MethodSource("typedPairs")
  void typedScopeIsTheTargetOfTheRequest(SearchPairCatalog.Pair pair) {
    assertNotNull(pair.request(), pair.toString());
    JsonNode scope = pair.typed().path("scope");
    List<String> errors = new ArrayList<>();
    for (Map.Entry<String, List<String>> target : SCOPE_FIELDS.entrySet()) {
      JsonNode ids = scope.path(target.getKey());
      Set<String> es = new HashSet<>();
      target
          .getValue()
          .forEach(f -> es.addAll(SearchPairCatalog.clauseValues(pair.request().path("body"), f)));
      if (ids.isMissingNode()
          ? !es.isEmpty()
          : !(ids.isArray() ? strings(ids) : Set.of(ids.asText())).equals(es)) {
        errors.add("scope " + target.getKey() + " is not " + es + " of the ES body");
      }
    }
    boolean admin = TypedSearchFixtures.roles(pair.node()).contains(UserRoles.ADMIN.name());
    if (scope.has("dacIds")
        && !admin
        && !strings(pair.node().path("user").path("dacIds"))
            .containsAll(strings(scope.get("dacIds")))) {
      errors.add("scope dacIds names a DAC that is not a DAC of the user");
    }
    JsonNode user = pair.node().path("user");
    if (scope.has("ownedByMe")
        && (!SearchPairCatalog.clauseValues(pair.request().path("body"), "createUserId")
                .equals(Set.of(user.path("userId").asText()))
            || !SearchPairCatalog.clauseValues(
                    pair.request().path("body"), "study.dataCustodianEmail")
                .equals(user.has("email") ? Set.of(user.get("email").asText()) : Set.of()))) {
      errors.add("an ownedByMe request names the id and email of the user");
    }
    assertEquals(List.of(), errors, pair.toString());
  }

  /** Each user id, email, institution, and DAC that the ES body names is one of the user. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("pairs")
  void requestNamesOnlyTheUser(SearchPairCatalog.Pair pair) {
    assertNotNull(pair.request(), pair.toString());
    JsonNode body = pair.request().path("body");
    JsonNode user = pair.node().path("user");
    Set<String> userId = user.has("userId") ? Set.of(user.get("userId").asText()) : Set.of();
    Map<String, Set<String>> own =
        Map.of(
            "createUserId",
            userId,
            "study.dataSubmitterId",
            userId,
            "study.dataCustodianEmail",
            user.has("email") ? Set.of(user.get("email").asText()) : Set.of(),
            "submitter.institution.id",
            user.has("institutionId") ? Set.of(user.get("institutionId").asText()) : Set.of());
    List<String> errors = new ArrayList<>();
    own.forEach(
        (field, values) -> {
          if (!values.containsAll(SearchPairCatalog.clauseValues(body, field))) {
            errors.add("the ES body names a " + field + " that is not of the user");
          }
        });
    boolean admin = TypedSearchFixtures.roles(pair.node()).contains(UserRoles.ADMIN.name());
    if (!admin
        && !strings(user.path("dacIds"))
            .containsAll(SearchPairCatalog.clauseValues(body, "dacId"))) {
      errors.add("the ES body names a DAC that is not a DAC of the user");
    }
    assertEquals(List.of(), errors, pair.toString());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("typedPairs")
  void typedSearchIsTheSearchBoxOfTheRequest(SearchPairCatalog.Pair pair) {
    assertNotNull(pair.request(), pair.toString());
    JsonNode search = pair.typed().path("search");
    List<String> texts = SearchPairCatalog.searchTexts(pair.request().path("body"));
    assertEquals(
        search.isMissingNode() ? List.of() : List.of(search.asText()), texts, pair.toString());
  }

  /** The method is the one of the request source, with the role and DACs of the user. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("dashboardPairs")
  void dashboardPairNamesTheMethodOfItsRequest(SearchPairCatalog.Pair pair) {
    JsonNode dashboard = pair.node().path("dashboard");
    String method = dashboard.path("method").asText();
    List<String> errors = new ArrayList<>();
    boolean dac = "getDacSearchCounts".equals(method);
    Set<String> names = dac ? Set.of("method", "isChair", "dacIds") : Set.of("method");
    fields(dashboard, names, names, "dashboard", errors);
    if (!dashboardMethods().contains(method)
        || pair.request() == null
        || !pair.request().path("source").asText().endsWith("." + method)) {
      errors.add("method is a DashboardSearchService method that the request source names");
    }
    boolean chair = TypedSearchFixtures.roles(pair.node()).contains(UserRoles.CHAIRPERSON.name());
    if (dac
        && (!dashboard.path("isChair").isBoolean()
            || dashboard.path("isChair").asBoolean() != chair
            || !strings(dashboard.path("dacIds"))
                .equals(strings(pair.node().path("user").path("dacIds"))))) {
      errors.add("isChair and dacIds are the role and DACs of the user");
    }
    assertEquals(List.of(), errors, pair.toString());
  }

  private static Set<String> dashboardMethods() {
    return Arrays.stream(DashboardSearchService.class.getDeclaredMethods())
        .filter(m -> Modifier.isAbstract(m.getModifiers()))
        .map(Method::getName)
        .collect(Collectors.toCollection(TreeSet::new));
  }

  @Test
  void catalogCoversEveryCallerAndDashboardMethod() throws Exception {
    assertEquals(
        new TreeSet<>(CALLERS),
        pairs()
            .map(p -> p.node().path("caller").asText())
            .collect(Collectors.toCollection(TreeSet::new)));
    assertEquals(
        dashboardMethods(),
        dashboardPairs()
            .map(p -> p.node().path("dashboard").path("method").asText())
            .collect(Collectors.toCollection(TreeSet::new)));
  }

  /**
   * Each key of the registry is in a typed request: each scope, projection, filter, facet and sort
   * of each view and asset type, and the library Studies tab without a sort.
   */
  @Test
  void typedRequestsCoverEveryKeyOfTheRegistry() throws Exception {
    Map<String, JsonNode> registry = TypedSearchFixtures.registry();
    Set<String> expected = new TreeSet<>();
    for (JsonNode view : registry.values()) {
      String name = view.path("view").asText();
      view.path("scopes").fieldNames().forEachRemaining(k -> expected.add(name + " scope " + k));
      view.path("scopeProjections")
          .forEach(
              r ->
                  r.path("permitted")
                      .forEach(k -> expected.add(name + " projection " + k.asText())));
      view.path("facets").forEach(k -> expected.add(name + " facet " + k.asText()));
      view.path("sorts").forEach(k -> expected.add(name + " sort " + k.asText()));
      view.path("filters").fieldNames().forEachRemaining(k -> expected.add(name + " filter " + k));
      for (Map.Entry<String, JsonNode> type : view.path("assetTypes").properties()) {
        String prefix = name + " " + type.getKey();
        expected.add(prefix);
        type.getValue().path("facets").forEach(k -> expected.add(prefix + " facet " + k.asText()));
        type.getValue().path("sorts").forEach(k -> expected.add(prefix + " sort " + k.asText()));
        type.getValue()
            .path("filters")
            .fieldNames()
            .forEachRemaining(k -> expected.add(prefix + " filter " + k));
      }
    }
    expected.add("studies library sort none");

    Set<String> used = new TreeSet<>();
    for (SearchPairCatalog.Pair pair : typedPairs().toList()) {
      JsonNode typed = pair.typed();
      String name = typed.path("view").asText();
      String prefix = typed.has("assetType") ? name + " " + typed.get("assetType").asText() : name;
      used.add(prefix);
      JsonNode view = registry.get(name);
      if (view == null || typed.path("scope").isEmpty()) {
        continue;
      }
      String scope = typed.path("scope").fieldNames().next();
      used.add(name + " scope " + scope);
      if (view.has("scopeProjections")) {
        used.add(
            name
                + " projection "
                + TypedSearchFixtures.projection(
                    typed,
                    view,
                    scope,
                    TypedSearchFixtures.roles(pair.node()),
                    TypedSearchFixtures.chairDacIds(pair.node())));
      }
      typed.path("facets").forEach(f -> used.add(prefix + " facet " + f.path("key").asText()));
      typed.path("filters").forEach(f -> used.add(prefix + " filter " + f.path("key").asText()));
      used.add(
          typed.has("sort")
              ? prefix + " sort " + typed.path("sort").path("key").asText()
              : prefix + " " + scope + " sort none");
    }
    expected.removeAll(used);
    assertEquals(Set.of(), expected, "registry keys that no pair covers");
  }
}
