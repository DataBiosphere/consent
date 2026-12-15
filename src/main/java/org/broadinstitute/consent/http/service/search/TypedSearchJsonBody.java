package org.broadinstitute.consent.http.service.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.Strictness;
import com.google.gson.TypeAdapter;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import org.broadinstitute.consent.http.util.gson.GsonUtil;

/**
 * Reads a typed search body as one strict JSON object in valid UTF-8 (typed search contract,
 * section 2). Gson alone ignores a repeated name and keeps the last value, so the reader refuses a
 * repeated name at each level, a byte order mark, and nesting deeper than a request needs.
 */
final class TypedSearchJsonBody {

  static final String NOT_A_JSON_OBJECT = "Request body must be one JSON object";
  static final String TOO_DEEP = "Request body is nested too deeply";

  /** The deepest request: the body, the filters, one filter, and its list of values. */
  private static final int MAX_CONTAINER_DEPTH = 4;

  private static final TypeAdapter<JsonElement> SCALARS =
      GsonUtil.getInstance().getAdapter(JsonElement.class);

  private TypedSearchJsonBody() {}

  static JsonObject read(byte[] body) {
    if (body.length >= 3
        && body[0] == (byte) 0xEF
        && body[1] == (byte) 0xBB
        && body[2] == (byte) 0xBF) {
      throw TypedSearchException.badRequest(NOT_A_JSON_OBJECT);
    }
    try (JsonReader reader = new JsonReader(utf8(body))) {
      reader.setStrictness(Strictness.STRICT);
      if (reader.peek() != JsonToken.BEGIN_OBJECT) {
        throw TypedSearchException.badRequest(NOT_A_JSON_OBJECT);
      }
      JsonObject request = object(reader, 1);
      // A strict reader throws on anything after the object.
      reader.peek();
      return request;
    } catch (IOException | IllegalStateException | JsonParseException e) {
      throw TypedSearchException.badRequest(NOT_A_JSON_OBJECT);
    }
  }

  private static JsonElement value(JsonReader reader, int depth) throws IOException {
    JsonToken token = reader.peek();
    if (token == JsonToken.BEGIN_OBJECT) {
      return object(reader, depth);
    }
    if (token == JsonToken.BEGIN_ARRAY) {
      return array(reader, depth);
    }
    return SCALARS.read(reader);
  }

  private static JsonObject object(JsonReader reader, int depth) throws IOException {
    requireDepth(depth);
    JsonObject object = new JsonObject();
    reader.beginObject();
    while (reader.hasNext()) {
      String name = reader.nextName();
      if (object.has(name)) {
        throw TypedSearchException.badRequest(
            "Duplicate field: " + TypedSearchException.echoed(name));
      }
      object.add(name, value(reader, depth + 1));
    }
    reader.endObject();
    return object;
  }

  private static JsonArray array(JsonReader reader, int depth) throws IOException {
    requireDepth(depth);
    JsonArray array = new JsonArray();
    reader.beginArray();
    while (reader.hasNext()) {
      array.add(value(reader, depth + 1));
    }
    reader.endArray();
    return array;
  }

  private static void requireDepth(int depth) {
    if (depth > MAX_CONTAINER_DEPTH) {
      throw TypedSearchException.badRequest(TOO_DEEP);
    }
  }

  private static Reader utf8(byte[] body) {
    return new InputStreamReader(
        new ByteArrayInputStream(body),
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT));
  }
}
