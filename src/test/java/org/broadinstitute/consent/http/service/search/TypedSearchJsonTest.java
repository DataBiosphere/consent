package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TypedSearchJsonTest {

  @Test
  void aWholeNumberIsReadAsALong() {
    assertEquals(0L, TypedSearchJson.wholeNumber(JsonParser.parseString("0")));
    assertEquals(-3L, TypedSearchJson.wholeNumber(JsonParser.parseString("-3")));
    assertEquals(
        Long.MAX_VALUE, TypedSearchJson.wholeNumber(JsonParser.parseString("9223372036854775807")));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"1.0", "1.5", "1e2", "\"1\"", "true", "null", "[1]", "9223372036854775808"})
  void anyOtherValueIsNotAWholeNumber(String value) {
    assertNull(TypedSearchJson.wholeNumber(JsonParser.parseString(value)));
  }

  @Test
  void aKeyMustBeText() {
    JsonObject empty = object("{}");
    JsonObject number = object("{\"key\":1}");

    assertEquals("x", TypedSearchJson.requiredKey(object("{\"key\":\"x\"}"), "sort"));
    assertRefused("Missing sort key", () -> TypedSearchJson.requiredKey(empty, "sort"));
    assertRefused("The sort key must be text", () -> TypedSearchJson.requiredKey(number, "sort"));
  }

  @Test
  void anObjectIsRead() {
    JsonElement array = JsonParser.parseString("[]");

    assertEquals(object("{}"), TypedSearchJson.object(JsonParser.parseString("{}"), "bad"));
    assertRefused("bad", () -> TypedSearchJson.object(array, "bad"));
  }

  @Test
  void onlyThePermittedFieldsAreRead() {
    JsonObject page = object("{\"offset\":0,\"cursor\":1}");

    TypedSearchJson.onlyFields(object("{\"offset\":0}"), Set.of("offset"), "page");
    assertRefused(
        "Unknown field in page: cursor",
        () -> TypedSearchJson.onlyFields(page, Set.of("offset"), "page"));
  }

  @Test
  void aKeyIsKnownOrRefusedWithTheMessage() {
    Function<String, SearchKey> keys =
        name -> SearchFieldRegistry.require(SearchView.DATASETS, SearchOperation.FILTER, name);

    assertEquals(DatasetSearchKey.DAC, TypedSearchJson.known(keys, "dac", "unknown"));
    assertRefused("unknown", () -> TypedSearchJson.known(keys, "dataTyp", "unknown"));
  }

  @Test
  void aCheckOfTheRegistryIsABadRequest() {
    Runnable refused =
        () -> SearchFieldRegistry.require(SearchView.DATASETS, SearchOperation.FILTER, "dataTyp");

    TypedSearchJson.checked(() -> {});
    assertRefused("Unknown filter key: dataTyp", () -> TypedSearchJson.checked(refused));
  }

  @Test
  void aStringIsText() {
    JsonElement number = JsonParser.parseString("1");
    JsonElement list = JsonParser.parseString("[]");

    assertEquals("a", TypedSearchJson.string(JsonParser.parseString("\"a\""), "search"));
    assertRefused("Field search must be text", () -> TypedSearchJson.string(number, "search"));
    assertRefused("Field search must be text", () -> TypedSearchJson.string(list, "search"));
  }

  @Test
  void aBooleanIsAJsonBoolean() {
    assertTrue(TypedSearchJson.isBoolean(JsonParser.parseString("true")));
    assertFalse(TypedSearchJson.isBoolean(JsonParser.parseString("\"true\"")));
    assertFalse(TypedSearchJson.isBoolean(JsonParser.parseString("{}")));
  }

  @Test
  void aRefusalOfTheRegistryIsABadRequest() {
    Supplier<SearchKey> refused =
        () -> SearchFieldRegistry.require(SearchView.DATASETS, SearchOperation.FILTER, "dataTyp");

    assertEquals("x", TypedSearchJson.wrapped(() -> "x"));
    assertRefused("Unknown filter key: dataTyp", () -> TypedSearchJson.wrapped(refused));
  }

  private static JsonObject object(String json) {
    return JsonParser.parseString(json).getAsJsonObject();
  }

  private static void assertRefused(String message, Executable call) {
    TypedSearchException e = assertThrows(TypedSearchException.class, call);
    assertEquals(400, e.status());
    assertEquals(message, e.getMessage());
  }
}
