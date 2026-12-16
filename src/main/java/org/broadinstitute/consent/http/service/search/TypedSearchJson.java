package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.TypedSearchException.badRequest;
import static org.broadinstitute.consent.http.service.search.TypedSearchException.echoed;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/** Typed reads of the parts of a typed search body. Each refusal is a 400 that names the part. */
final class TypedSearchJson {

  private static final Pattern WHOLE_NUMBER = Pattern.compile("-?\\d{1,20}");

  private TypedSearchJson() {}

  static JsonObject object(JsonElement value, String message) {
    if (!value.isJsonObject()) {
      throw badRequest(message);
    }
    return value.getAsJsonObject();
  }

  /** The {@code key} of a filter, facet or sort, which must be text. */
  static String requiredKey(JsonObject element, String kind) {
    JsonElement key = element.get("key");
    if (key == null) {
      throw badRequest("Missing %s key".formatted(kind));
    }
    if (!isString(key)) {
      throw badRequest("The %s key must be text".formatted(kind));
    }
    return key.getAsString();
  }

  static void onlyFields(JsonObject element, Set<String> permitted, String where) {
    for (String name : element.keySet()) {
      if (!permitted.contains(name)) {
        throw badRequest("Unknown field in %s: %s".formatted(where, echoed(name)));
      }
    }
  }

  /** The key from the registry, or a 400 with {@code message} when it is not permitted. */
  static SearchKey known(Function<String, SearchKey> keys, String name, String message) {
    try {
      return keys.apply(name);
    } catch (SearchFieldException e) {
      throw badRequest(message);
    }
  }

  /** Runs a check of the registry, and gives its refusal the status of a bad request. */
  static void checked(Runnable check) {
    try {
      check.run();
    } catch (SearchFieldException e) {
      throw badRequest(e.getMessage());
    }
  }

  /** Runs a check of the registry, and gives its refusal the status of a bad request. */
  static <T> T wrapped(Supplier<T> check) {
    try {
      return check.get();
    } catch (SearchFieldException e) {
      throw badRequest(e.getMessage());
    }
  }

  static String string(JsonElement value, String name) {
    if (!isString(value)) {
      throw badRequest("Field %s must be text".formatted(name));
    }
    return value.getAsString();
  }

  static boolean isString(JsonElement value) {
    return value instanceof JsonPrimitive primitive && primitive.isString();
  }

  /** PostgreSQL text cannot hold a NUL, so a bound text with one fails the query. */
  static boolean hasNul(String text) {
    return text.indexOf('\0') >= 0;
  }

  static boolean isBoolean(JsonElement value) {
    return value instanceof JsonPrimitive primitive && primitive.isBoolean();
  }

  /**
   * A JSON number written as a whole number, or null for any other value. {@code 1.0} and {@code
   * 1e2} are not whole numbers here, and nor is a number past the range of a long.
   */
  static Long wholeNumber(JsonElement value) {
    if (!(value instanceof JsonPrimitive primitive)
        || !primitive.isNumber()
        || !WHOLE_NUMBER.matcher(primitive.getAsString()).matches()) {
      return null;
    }
    try {
      return Long.parseLong(primitive.getAsString());
    } catch (NumberFormatException e) {
      return null;
    }
  }
}
