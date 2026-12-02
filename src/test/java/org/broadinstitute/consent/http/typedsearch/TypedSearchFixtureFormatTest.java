package org.broadinstitute.consent.http.typedsearch;

import static org.broadinstitute.consent.http.typedsearch.TypedSearchFixtures.fields;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Checks the format of each typed search fixture ({@code README.md} in the fixture folder): the
 * fields, the source document, the user, and the response envelope. The request and the response
 * body are checked against the contract by their own tests.
 */
class TypedSearchFixtureFormatTest {

  private static final Set<Integer> ERROR_STATUSES = Set.of(400, 403, 404, 413, 429, 500, 504);

  static Stream<String> fixtures() throws Exception {
    return TypedSearchFixtures.fixtures();
  }

  @Test
  void registryHasOnlyTheContractViews() {
    assertFalse(TypedSearchFixtures.registry().isEmpty());
    for (String view : TypedSearchFixtures.registry().keySet()) {
      assertTrue(Set.of("datasets", "studies", "assets", "counts").contains(view), view);
    }
  }

  @Test
  void fixturesExist() throws Exception {
    assertFalse(fixtures().toList().isEmpty());
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("fixtures")
  void fixtureHasTheFormat(String name) throws Exception {
    JsonNode fixture = TypedSearchFixtures.read(name);
    List<String> errors = new ArrayList<>();
    fields(
        fixture,
        Set.of("example", "source", "user", "request", "response"),
        Set.of("example", "source", "user", "request", "response"),
        "fixture",
        errors);
    if (!fixture.path("source").asText().startsWith("docs/plans/typed-search-")) {
      errors.add("source must name a typed search document");
    }

    fields(
        fixture.path("user"),
        Set.of("roles", "relation", "chairDacIds"),
        Set.of("roles"),
        "user",
        errors);
    Set<String> roles = TypedSearchFixtures.roles(fixture);
    if (roles.isEmpty()) {
      errors.add("user.roles must have at least one role");
    }
    for (String role : roles) {
      try {
        UserRoles.valueOf(role);
      } catch (IllegalArgumentException e) {
        errors.add("unknown role: " + role);
      }
    }
    JsonNode chairDacIds = fixture.path("user").path("chairDacIds");
    if (!chairDacIds.isMissingNode()
        && (!roles.contains("CHAIRPERSON")
            || !chairDacIds.isArray()
            || chairDacIds.isEmpty()
            || !allPositiveInts(chairDacIds))) {
      errors.add("user.chairDacIds is a list of DAC ids, for a user with the CHAIRPERSON role");
    }

    JsonNode response = fixture.path("response");
    if (!response.path("status").isInt()) {
      errors.add("response.status must be a whole JSON number");
    }
    int status = response.path("status").asInt();
    if (status == 200) {
      fields(response, Set.of("status", "body"), Set.of("status", "body"), "response", errors);
    } else if (ERROR_STATUSES.contains(status)) {
      fields(
          response, Set.of("status", "body", "serverCheck"), Set.of("status"), "response", errors);
      JsonNode body = response.path("body");
      boolean errorBody =
          body.size() == 2 && body.path("message").isTextual() && body.path("code").isInt();
      if (status == 429
          ? response.has("body")
          : !errorBody || body.path("code").asInt() != status) {
        errors.add("an error body is { message, code: the status }; a 429 has none (section 9)");
      }
      if (response.has("serverCheck") && !response.get("serverCheck").isTextual()) {
        errors.add("serverCheck must be text: the reason for the error");
      }
      if (status == 404 && !response.has("serverCheck")) {
        errors.add("a 404 needs a serverCheck: the test cannot tell that a target is missing");
      }
    } else {
      errors.add("response.status must be 200 or a status of the contract: " + status);
    }
    assertEquals(List.of(), errors, name);
  }

  private static boolean allPositiveInts(JsonNode list) {
    for (JsonNode id : list) {
      if (!id.isInt() || id.asInt() < 1) {
        return false;
      }
    }
    return true;
  }

  @Test
  void mapperRejectsContentAfterTheFirstValue() {
    assertThrows(
        Exception.class, () -> TypedSearchFixtures.MAPPER.readTree("{\"view\":\"datasets\"} {}"));
  }
}
