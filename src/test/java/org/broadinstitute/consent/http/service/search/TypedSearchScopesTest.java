package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.google.gson.JsonParser;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

class TypedSearchScopesTest {

  private static final TypedSearchLimits SMALL = new TypedSearchLimits(1_000, 5, 2, 2, 3, 4, 6);

  private final TypedSearchScopes scopes = new TypedSearchScopes(TypedSearchLimits.DEFAULT);

  static Stream<Arguments> validScopes() {
    return Stream.of(
        arguments("{\"library\":null}", new SearchScope.Library(null)),
        arguments("{\"library\":\"nhgri\"}", new SearchScope.Library("nhgri")),
        arguments("{\"ownedByMe\":true}", new SearchScope.OwnedByMe()),
        arguments("{\"dacIds\":[3,1,3]}", new SearchScope.Dacs(List.of(3, 1, 3))),
        arguments("{\"studyId\":2147483647}", new SearchScope.Study(Integer.MAX_VALUE)),
        arguments("{\"datasetIds\":[10]}", new SearchScope.Datasets(List.of(10))),
        arguments(
            "{\"datasetIdentifiers\":[\"DUOS-000123\"]}",
            new SearchScope.DatasetIdentifiers(List.of("DUOS-000123"))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("validScopes")
  void theDatasetsViewReadsEachScopeAsSent(String scope, SearchScope expected) {
    assertEquals(expected, parse(scopes, scope, SearchView.DATASETS));
  }

  static Stream<Arguments> badScopes() {
    return Stream.of(
        arguments("{}", "The scope must have exactly one key"),
        arguments("[]", "The scope must have exactly one key"),
        arguments("{\"library\":null,\"ownedByMe\":true}", "The scope must have exactly one key"),
        arguments("{\"institution\":1}", "Scope not accepted by view datasets: institution"),
        arguments("{\"library\":\"nhgrii\"}", "Scope value not valid: library"),
        arguments("{\"library\":5}", "Scope value not valid: library"),
        arguments("{\"ownedByMe\":false}", "Scope value not valid: ownedByMe"),
        arguments("{\"ownedByMe\":\"true\"}", "Scope value not valid: ownedByMe"),
        arguments("{\"studyId\":0}", "Scope value not valid: studyId"),
        arguments("{\"studyId\":1.0}", "Scope value not valid: studyId"),
        arguments("{\"datasetIds\":[]}", "Scope value not valid: datasetIds"),
        arguments("{\"datasetIds\":[1,\"2\"]}", "Scope value not valid: datasetIds"),
        arguments("{\"datasetIds\":[2147483648]}", "Scope value not valid: datasetIds"),
        arguments("{\"dacIds\":3}", "Scope value not valid: dacIds"),
        arguments("{\"datasetIdentifiers\":[\" \"]}", "Scope value not valid: datasetIdentifiers"),
        arguments("{\"datasetIdentifiers\":[1]}", "Scope value not valid: datasetIdentifiers"));
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("badScopes")
  void aScopeThatIsNotValidIsABadRequest(String scope, String message) {
    assertRefused(scopes, scope, SearchView.DATASETS, message);
  }

  @Test
  void aMissingScopeIsABadRequest() {
    TypedSearchException e =
        assertThrows(TypedSearchException.class, () -> scopes.parse(null, SearchView.DATASETS));

    assertEquals("Missing field: scope", e.getMessage());
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "STUDIES | {\"dacIds\":[3]} | Scope not accepted by view studies: dacIds",
        "STUDIES | {\"datasetIdentifiers\":[\"DUOS-1\"]}"
            + " | Scope not accepted by view studies: datasetIdentifiers",
        "ASSETS | {\"studyId\":42} | Scope not accepted by view assets: studyId",
        "COUNTS | {\"datasetIds\":[1]} | Scope not accepted by view counts: datasetIds",
        "COUNTS | {\"institution\":1} | Scope not accepted by view counts: institution"
      })
  void aScopeTheViewDoesNotAcceptIsABadRequest(SearchView view, String scope, String message) {
    assertRefused(scopes, scope, view, message);
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "STUDIES | {\"studyId\":42}",
        "ASSETS | {\"ownedByMe\":true}",
        "COUNTS | {\"library\":null}"
      })
  void eachViewAcceptsItsScopes(SearchView view, String scope) {
    assertDoesNotThrow(() -> parse(scopes, scope, view));
  }

  @Test
  void aListPastTheLimitIsABadRequest() {
    assertRefused(
        new TypedSearchScopes(SMALL),
        "{\"dacIds\":[1,2,3]}",
        SearchView.DATASETS,
        "Scope dacIds has more than 2 values");
  }

  @Test
  void anIdentifierIsMeasuredInCodePoints() {
    TypedSearchScopes small = new TypedSearchScopes(SMALL);
    String four = "😀".repeat(4);

    assertEquals(
        new SearchScope.DatasetIdentifiers(List.of(four)),
        parse(small, "{\"datasetIdentifiers\":[\"%s\"]}".formatted(four), SearchView.DATASETS));
    assertRefused(
        small,
        "{\"datasetIdentifiers\":[\"%s\"]}".formatted(four + "a"),
        SearchView.DATASETS,
        "Scope value not valid: datasetIdentifiers");
  }

  @Test
  void anIdentifierWithANulIsRefused() {
    assertRefused(
        new TypedSearchScopes(SMALL),
        "{\"datasetIdentifiers\":[\"DUOS-\\u0000\"]}",
        SearchView.DATASETS,
        "Scope value not valid: datasetIdentifiers");
  }

  @ParameterizedTest
  @CsvSource({
    "ownedByMe, DATASUBMITTER",
    "ownedByMe, CHAIRPERSON",
    "ownedByMe, ADMIN",
    "dacIds, CHAIRPERSON",
    "dacIds, MEMBER",
    "dacIds, ADMIN"
  })
  void eachRoleOfTheScopeCanUseIt(String scopeName, UserRoles role) {
    SearchScope scope = scopeNamed(scopeName);

    assertDoesNotThrow(() -> TypedSearchScopes.requirePermitted(scope, caller(role)));
  }

  @ParameterizedTest
  @CsvSource({
    "ownedByMe, RESEARCHER",
    "ownedByMe, MEMBER",
    "ownedByMe, SIGNINGOFFICIAL",
    "dacIds, RESEARCHER",
    "dacIds, DATASUBMITTER"
  })
  void anotherRoleIsForbidden(String scopeName, UserRoles role) {
    SearchScope scope = scopeNamed(scopeName);

    TypedSearchException e =
        assertThrows(
            TypedSearchException.class,
            () -> TypedSearchScopes.requirePermitted(scope, caller(role)));

    assertEquals(403, e.status());
    assertEquals("Not permitted: " + scopeName, e.getMessage());
  }

  @Test
  void theOtherScopesAreForEachUser() {
    SearchCaller researcher = caller(UserRoles.RESEARCHER);

    validScopes()
        .map(arguments -> (SearchScope) arguments.get()[1])
        .filter(scope -> !(scope instanceof SearchScope.OwnedByMe))
        .filter(scope -> !(scope instanceof SearchScope.Dacs))
        .forEach(
            scope ->
                assertDoesNotThrow(() -> TypedSearchScopes.requirePermitted(scope, researcher)));
  }

  private static SearchScope scopeNamed(String scopeName) {
    return "ownedByMe".equals(scopeName)
        ? new SearchScope.OwnedByMe()
        : new SearchScope.Dacs(List.of(1));
  }

  private static SearchScope parse(TypedSearchScopes scopes, String scope, SearchView view) {
    return scopes.parse(JsonParser.parseString(scope), view);
  }

  private static void assertRefused(
      TypedSearchScopes scopes, String scope, SearchView view, String message) {
    TypedSearchException e =
        assertThrows(TypedSearchException.class, () -> parse(scopes, scope, view));
    assertEquals(400, e.status());
    assertEquals(message, e.getMessage());
  }

  private static SearchCaller caller(UserRoles role) {
    return new SearchCaller(1, "user@example.com", Set.of(role), Set.of(), Set.of(), null);
  }
}
