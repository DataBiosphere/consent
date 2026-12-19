package org.broadinstitute.consent.http.service.search.parity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.Bound;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.NotBound;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog.Pair;
import org.junit.jupiter.api.Test;

class ParityBindingsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static Pair pair(String id) throws IOException {
    return SearchPairCatalog.pairs().stream()
        .filter(p -> p.id().equals(id))
        .findFirst()
        .orElseThrow();
  }

  private static ParityBindings bindings(
      Map<String, Integer> userIds,
      Map<String, Integer> dacIds,
      Map<String, String> datasetIdentifiers) {
    return new ParityBindings(userIds, null, dacIds, null, null, datasetIdentifiers, null);
  }

  private static JsonNode json(String text) throws IOException {
    return MAPPER.readTree(text);
  }

  @Test
  void bindsASearchTextThatIsABoundIdentifier() throws IOException {
    Bound bound =
        (Bound)
            ParityBindings.apply(
                pair("search-identifier"),
                bindings(null, null, Map.of("DUOS-000102", "DUOS-900003")));

    assertEquals("DUOS-900003", bound.typed().path("search").asText());
    assertEquals("DUOS-900003", bound.esBody().findValue("multi_match").path("query").asText());
  }

  @Test
  void anIdentifierSearchWithoutABindingIsNotBound() throws IOException {
    NotBound notBound =
        (NotBound)
            ParityBindings.apply(
                pair("search-identifier"),
                bindings(null, null, Map.of("DUOS-000101", "DUOS-900004")));

    assertTrue(notBound.missing().contains("datasetIdentifiers:DUOS-000102"));
  }

  @Test
  void aSearchTextThatIsNotAnIdentifierStays() throws IOException {
    // A binding whose key equals the text does not rewrite text that is not an identifier.
    Bound bound =
        (Bound)
            ParityBindings.apply(
                pair("search-email"),
                bindings(null, null, Map.of("pi@example.org", "DUOS-009001")));

    assertEquals("pi@example.org", bound.typed().path("search").asText());
    assertEquals("pi@example.org", bound.esBody().findValue("multi_match").path("query").asText());
  }

  @Test
  void bindsTheDacOfTheScopeTheUserAndTheEsBody() throws IOException {
    Pair pair = pair("manage-dac");
    BoundPair result =
        ParityBindings.apply(pair, bindings(Map.of("31", 900), Map.of("3", 12), null));
    Bound bound = (Bound) result;
    assertEquals(json("[12]"), bound.esBody().at("/query/terms/dacId"));
    assertEquals(json("[12]"), bound.typed().at("/scope/dacIds"));
    assertEquals(900, bound.user().get("userId").asInt());
    assertEquals(json("[12]"), bound.user().get("dacIds"));
    assertEquals(json("[12]"), bound.user().get("chairDacIds"));
    // The catalog itself is left as it was.
    assertEquals(json("[3]"), pair.request().at("/body/query/terms/dacId"));
    assertEquals(31, pair.node().at("/user/userId").asInt());
  }

  @Test
  void missingBindingGivesNotBound() throws IOException {
    BoundPair result = ParityBindings.apply(pair("manage-dac"), bindings(null, null, null));
    NotBound notBound = (NotBound) result;
    assertEquals(List.of("dacIds:3", "userIds:31"), List.copyOf(notBound.missing()));
  }

  @Test
  void missingEmailNamesNoAddress() throws IOException {
    Pair pair =
        SearchPairCatalog.pairs().stream()
            .filter(p -> p.node().at("/user/email").isTextual())
            .findFirst()
            .orElseThrow();
    NotBound notBound =
        (NotBound)
            ParityBindings.apply(
                pair,
                new ParityBindings(
                    Map.of("21", 1, "31", 2),
                    null,
                    Map.of("3", 4, "8", 5),
                    null,
                    null,
                    null,
                    null));
    assertTrue(notBound.missing().contains("emails"));
    String email = pair.node().at("/user/email").asText();
    assertFalse(notBound.missing().toString().contains(email));
  }

  @Test
  void identifierBindingIgnoresCase() throws IOException {
    Bound bound =
        (Bound)
            ParityBindings.apply(
                pair("dataset-page-identifier-lower-case"),
                bindings(null, null, Map.of("DUOS-000101", "DUOS-009001")));
    assertEquals(
        "duos-009001",
        bound.esBody().at("/query/bool/must/1/match_phrase/datasetIdentifier").asText());
    assertEquals("duos-009001", bound.typed().at("/scope/datasetIdentifiers/0").asText());
  }

  /** A synthetic pair whose ES body is the text and that has no typed node or user. */
  private static Pair esPair(String body) throws IOException {
    return new Pair(
        "f.json", "p", json("{\"endpoint\":\"v2\",\"body\":" + body + "}"), json("{\"id\":\"p\"}"));
  }

  private static final ParityBindings ES_BINDINGS =
      new ParityBindings(
          Map.of("31", 900),
          Map.of("old@example.org", "new@example.org"),
          Map.of("3", 12),
          null,
          Map.of("7", 70),
          null,
          null);

  @Test
  void identifiersThatDifferOnlyInCaseAreRefused() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new ParityBindings(
                null,
                null,
                null,
                null,
                null,
                Map.of("DUOS-000101", "DUOS-009001", "duos-000101", "DUOS-009002"),
                null));
  }

  @Test
  void bindsTheValueOfATermObject() throws IOException {
    Bound bound =
        (Bound)
            ParityBindings.apply(
                esPair("{\"query\":{\"term\":{\"createUserId\":{\"value\":31}}}}"), ES_BINDINGS);
    assertEquals(json("{\"value\":900}"), bound.esBody().at("/query/term/createUserId"));
  }

  @Test
  void aKnownFieldWithAnObjectItCannotBindIsNotBound() throws IOException {
    NotBound notBound =
        (NotBound)
            ParityBindings.apply(
                esPair("{\"query\":{\"range\":{\"createUserId\":{\"gte\":31}}}}"), ES_BINDINGS);
    assertEquals(List.of("createUserId"), List.copyOf(notBound.missing()));
  }

  @Test
  void aKeywordFieldBindsLikeItsBaseField() throws IOException {
    Bound bound =
        (Bound)
            ParityBindings.apply(
                esPair(
                    "{\"query\":{\"bool\":{\"should\":["
                        + "{\"terms\":{\"study.dataCustodianEmail.keyword\":[\"old@example.org\"]}},"
                        + "{\"term\":{\"dacId.keyword\":{\"value\":\"3\"}}}]}}}"),
                ES_BINDINGS);
    assertEquals(
        json("[\"new@example.org\"]"),
        bound.esBody().at("/query/bool/should/0/terms/study.dataCustodianEmail.keyword"));
    assertEquals(
        json("{\"value\":\"12\"}"), bound.esBody().at("/query/bool/should/1/term/dacId.keyword"));
  }

  @Test
  void aKeywordFieldWithNoBindingIsNotBound() throws IOException {
    NotBound notBound =
        (NotBound)
            ParityBindings.apply(
                esPair(
                    "{\"query\":{\"terms\":{\"study.dataCustodianEmail.keyword\":[\"x@example.org\"]}}}"),
                ES_BINDINGS);
    assertEquals(List.of("emails"), List.copyOf(notBound.missing()));
  }

  @Test
  void bindsTheValuesOfAnIdsQueryAsDatasets() throws IOException {
    Bound bound =
        (Bound)
            ParityBindings.apply(esPair("{\"query\":{\"ids\":{\"values\":[\"7\"]}}}"), ES_BINDINGS);
    assertEquals(json("[\"70\"]"), bound.esBody().at("/query/ids/values"));

    NotBound notBound =
        (NotBound)
            ParityBindings.apply(esPair("{\"query\":{\"ids\":{\"values\":[\"8\"]}}}"), ES_BINDINGS);
    assertEquals(List.of("datasetIds:8"), List.copyOf(notBound.missing()));
  }

  @Test
  void twoKeysWithOneValueIsRefused() {
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class, () -> bindings(null, Map.of("3", 12, "8", 12), null));
    assertEquals("Two catalog values bind to the same value", e.getMessage());
  }

  @Test
  void hasUserBindingsIsTrueForUserIdsOrEmails() {
    assertFalse(bindings(null, Map.of("3", 12), null).hasUserBindings());
    assertTrue(bindings(Map.of("31", 900), null, null).hasUserBindings());
    assertTrue(
        new ParityBindings(null, Map.of("a", "b"), null, null, null, null, null).hasUserBindings());
  }
}
