package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Parses the request of each typed search fixture. A 400, and a 403 that the roles explain, must
 * fail with the status and message of the fixture. Every other request must pass: its 404 or 403
 * comes from a check of the targets, after the parser.
 */
class TypedSearchFixtureRequestTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final TypedSearchRequestParser PARSER =
      new TypedSearchRequestParser(TypedSearchLimits.DEFAULT);

  static Stream<String> fixtures() throws IOException, URISyntaxException {
    Path root = root();
    try (Stream<Path> files = Files.walk(root)) {
      return files
          .filter(file -> file.toString().endsWith(".json"))
          .map(file -> root.relativize(file).toString())
          .filter(name -> !name.startsWith("registry") && !name.startsWith("self-test"))
          .sorted()
          .toList()
          .stream();
    }
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("fixtures")
  void theParserGivesTheStatusOfTheFixture(String name) throws Exception {
    JsonNode fixture = MAPPER.readTree(Files.readString(root().resolve(name)));
    byte[] body = MAPPER.writeValueAsBytes(fixture.get("request"));
    SearchCaller caller =
        caller(fixture.at("/user/roles"), fixture.at("/user/chairDacIds"), fixture.get("request"));
    JsonNode response = fixture.get("response");
    int status = response.get("status").asInt();
    boolean roleRule = status == 400 || (status == 403 && !response.has("serverCheck"));

    if (roleRule) {
      TypedSearchException e =
          assertThrows(TypedSearchException.class, () -> PARSER.parse(body, caller), name);
      assertEquals(status, e.status(), name);
      assertEquals(response.at("/body/message").asText(), e.getMessage(), name);
    } else {
      assertDoesNotThrow(() -> PARSER.parse(body, caller), name);
    }
  }

  static Stream<JsonNode> selfTestRequests() throws IOException, URISyntaxException {
    JsonNode cases = MAPPER.readTree(Files.readString(root().resolve("self-test/requests.json")));
    return StreamSupport.stream(cases.spliterator(), false);
  }

  /** Each request of the self-test breaks a rule: a 403 when it names {@code access}, else 400. */
  @ParameterizedTest(name = "{0}")
  @MethodSource("selfTestRequests")
  void eachSelfTestRequestIsRefused(JsonNode selfTest) throws Exception {
    byte[] body = MAPPER.writeValueAsBytes(selfTest.get("request"));
    JsonNode roles =
        selfTest.has("roles") ? selfTest.get("roles") : MAPPER.readTree("[\"RESEARCHER\"]");
    SearchCaller caller = caller(roles, selfTest.path("chairDacIds"), selfTest.get("request"));

    TypedSearchException e =
        assertThrows(TypedSearchException.class, () -> PARSER.parse(body, caller));

    assertEquals(selfTest.path("access").asBoolean() ? 403 : 400, e.status());
  }

  @Test
  void theLibraryKeysAreThoseOfTheRegistryFixture() throws Exception {
    JsonNode registry = MAPPER.readTree(Files.readString(root().resolve("registry/datasets.json")));
    Set<String> keys = new HashSet<>();
    registry.get("libraries").forEach(key -> keys.add(key.asText()));

    assertEquals(keys, SearchLibraries.KEYS);
  }

  /**
   * The caller of a request. A Chairperson whose DACs the case does not name chairs each requested
   * DAC, as the fixture tests assume.
   */
  private static SearchCaller caller(JsonNode roleNames, JsonNode named, JsonNode request) {
    Set<UserRoles> roles = new HashSet<>();
    roleNames.forEach(role -> roles.add(UserRoles.valueOf(role.asText())));
    Set<Integer> chairDacIds = new HashSet<>();
    JsonNode chaired =
        named.isMissingNode() && roles.contains(UserRoles.CHAIRPERSON)
            ? request.at("/scope/dacIds")
            : named;
    chaired.forEach(id -> chairDacIds.add(id.asInt()));
    return new SearchCaller(1, "user@example.com", roles, chairDacIds, chairDacIds, null);
  }

  private static Path root() throws URISyntaxException {
    return Path.of(
        Objects.requireNonNull(
                TypedSearchFixtureRequestTest.class
                    .getClassLoader()
                    .getResource("fixtures/typed-search"))
            .toURI());
  }
}
