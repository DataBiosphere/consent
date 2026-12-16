package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TypedSearchJsonBodyTest {

  @Test
  void theDeepestRequestIsRead() {
    String body = "{\"filters\":[{\"key\":\"dac\",\"values\":[\"x\"]}],\"scope\":{\"dacIds\":[1]}}";

    assertEquals(
        "x",
        TypedSearchJsonBody.read(bytes(body))
            .getAsJsonArray("filters")
            .get(0)
            .getAsJsonObject()
            .getAsJsonArray("values")
            .get(0)
            .getAsString());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"", "[]", "5", "null", "{} {}", "{\"view\":'datasets'}", "{\"a\":1,}", "{\"a\""})
  void aBodyThatIsNotOneStrictObjectIsRefused(String body) {
    assertRefused("Request body must be one JSON object", bytes(body));
  }

  @Test
  void aByteOrderMarkIsRefused() {
    assertRefused("Request body must be one JSON object", bytes("﻿{}"));
  }

  @Test
  void aBodyThatOnlyStartsLikeAByteOrderMarkIsNotReadAsOne() {
    assertRefused("Request body must be one JSON object", new byte[] {(byte) 0xEF, 'x', 'x'});
    assertRefused(
        "Request body must be one JSON object", new byte[] {(byte) 0xEF, (byte) 0xBB, 'x'});
  }

  @Test
  void malformedUtf8IsRefused() {
    assertRefused(
        "Request body must be one JSON object",
        new byte[] {'{', '"', 'a', '"', ':', '"', (byte) 0xC3, '"', '}'});
  }

  @Test
  void aNumberOfAThousandAndTwentyFourCharactersIsRefused() {
    String longest = "9".repeat(1023);

    assertEquals(
        longest, TypedSearchJsonBody.read(bytes("{\"a\":" + longest + "}")).get("a").getAsString());
    assertRefused("Request body must be one JSON object", bytes("{\"a\":" + longest + "9}"));
  }

  @Test
  void aRepeatedNameIsRefusedAtEachLevel() {
    assertRefused("Duplicate field: view", bytes("{\"view\":\"a\",\"view\":\"b\"}"));
    assertRefused("Duplicate field: key", bytes("{\"sort\":{\"key\":\"a\",\"key\":\"b\"}}"));
  }

  @Test
  void aRepeatedLongNameIsCut() {
    String name = "n".repeat(70);

    assertRefused(
        "Duplicate field: " + "n".repeat(64) + "…",
        bytes("{\"%s\":1,\"%s\":2}".formatted(name, name)));
  }

  @Test
  void nestingPastTheDeepestRequestIsRefused() {
    assertRefused("Request body is nested too deeply", bytes("{\"a\":[{\"b\":[[1]]}]}"));
    assertRefused("Request body is nested too deeply", bytes("{\"a\":[{\"b\":[{}]}]}"));
  }

  private static void assertRefused(String message, byte[] body) {
    TypedSearchException e =
        assertThrows(TypedSearchException.class, () -> TypedSearchJsonBody.read(body));
    assertEquals(400, e.status());
    assertEquals(message, e.getMessage());
  }

  private static byte[] bytes(String body) {
    return body.getBytes(StandardCharsets.UTF_8);
  }
}
