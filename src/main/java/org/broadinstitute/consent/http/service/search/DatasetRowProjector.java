package org.broadinstitute.consent.http.service.search;

import static java.util.Map.entry;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * Builds a response row of the {@code datasets} view from a search document. It copies only the
 * fields that the row class returns for the projection, and each as a value of its type: a number,
 * a text, a boolean, a list of texts, or a data use. The search document holds free-form maps and
 * whole user objects, and a value of a different type is left out, so a row never holds a part of
 * the document that the projection does not name.
 *
 * <p>A field without a value is absent from the row: no null, no empty text, and no empty list.
 * {@code dataUse} is the exception and is always present (typed search contract, section 7).
 */
public final class DatasetRowProjector {

  private enum Kind {
    INTEGER,
    TEXT,
    BOOLEAN,
    TEXT_LIST,
    DATA_USE
  }

  private static final List<String> DATA_USE_LISTS = List.of("primary", "secondary");
  private static final List<String> DATA_USE_TERM_FIELDS = List.of("code", "description");

  /** The type of each field that a projection can name. A field that is not here fails. */
  private static final Map<String, Kind> KINDS =
      Map.ofEntries(
          entry("datasetId", Kind.INTEGER),
          entry("datasetIdentifier", Kind.TEXT),
          entry("datasetName", Kind.TEXT),
          entry("accessManagement", Kind.TEXT),
          entry("dacApproval", Kind.BOOLEAN),
          entry("requestLocation", Kind.TEXT),
          entry("soApprovalModel", Kind.TEXT),
          entry("participantCount", Kind.INTEGER),
          entry("dacId", Kind.INTEGER),
          entry("dataLocation", Kind.TEXT),
          entry("url", Kind.TEXT),
          entry("instantApprovalEligible", Kind.BOOLEAN),
          entry("deletable", Kind.BOOLEAN),
          entry("hasInstitutionCertification", Kind.BOOLEAN),
          entry("createUserDisplayName", Kind.TEXT),
          entry("dataUse", Kind.DATA_USE),
          entry("dac.dacId", Kind.INTEGER),
          entry("dac.dacName", Kind.TEXT),
          entry("dac.dacEmail", Kind.TEXT),
          entry("submitter.displayName", Kind.TEXT),
          entry("study.studyId", Kind.INTEGER),
          entry("study.studyName", Kind.TEXT),
          entry("study.phsId", Kind.TEXT),
          entry("study.description", Kind.TEXT),
          entry("study.species", Kind.TEXT),
          entry("study.phenotype", Kind.TEXT),
          entry("study.piName", Kind.TEXT),
          entry("study.dataTypes", Kind.TEXT_LIST),
          entry("study.dataCustodianEmail", Kind.TEXT_LIST),
          entry("study.dataSubmitterEmail", Kind.TEXT));

  private DatasetRowProjector() {}

  /**
   * The response row of one document. The document does not change.
   *
   * @throws IllegalArgumentException if the projection cannot read a row of the class: the caller
   *     must answer as for a dataset that does not exist, not with an empty row
   */
  public static JsonObject project(
      JsonObject document, DatasetProjection projection, DatasetRowClass rowClass) {
    List<String> fields = rowClass.returnedFields(projection);
    if (fields.isEmpty()) {
      throw new IllegalArgumentException(
          "The %s projection cannot read a %s row".formatted(projection, rowClass));
    }
    JsonObject row = new JsonObject();
    for (String field : fields) {
      Kind kind = KINDS.get(field);
      if (kind == null) {
        throw new IllegalStateException("No type for the projection field " + field);
      }
      String[] path = field.split("\\.");
      JsonElement value = typed(kind, read(document, path));
      if (value != null) {
        write(row, path, value);
      }
    }
    return row;
  }

  /** The value at the path, or null. Each step but the last must be an object. */
  private static JsonElement read(JsonElement document, String... path) {
    JsonElement current = document;
    for (String name : path) {
      if (current == null || !current.isJsonObject()) {
        return null;
      }
      current = current.getAsJsonObject().get(name);
    }
    return current;
  }

  private static void write(JsonObject row, String[] path, JsonElement value) {
    JsonObject target = row;
    for (int i = 0; i < path.length - 1; i++) {
      if (!target.has(path[i])) {
        target.add(path[i], new JsonObject());
      }
      target = target.getAsJsonObject(path[i]);
    }
    target.add(path[path.length - 1], value);
  }

  /** A new value of the kind, or null when the document has no value of that kind. */
  private static JsonElement typed(Kind kind, JsonElement value) {
    return switch (kind) {
      case INTEGER -> integer(value);
      case TEXT -> text(value);
      case BOOLEAN ->
          value instanceof JsonPrimitive p && p.isBoolean()
              ? new JsonPrimitive(p.getAsBoolean())
              : null;
      case TEXT_LIST -> {
        JsonArray texts = texts(value);
        yield texts.isEmpty() ? null : texts;
      }
      case DATA_USE -> dataUse(value);
    };
  }

  private static JsonElement integer(JsonElement value) {
    if (!(value instanceof JsonPrimitive p) || !p.isNumber()) {
      return null;
    }
    BigDecimal number = p.getAsBigDecimal();
    return number.stripTrailingZeros().scale() <= 0
        ? new JsonPrimitive(number.toBigInteger())
        : null;
  }

  private static JsonElement text(JsonElement value) {
    return value instanceof JsonPrimitive p && p.isString() && !p.getAsString().isEmpty()
        ? new JsonPrimitive(p.getAsString())
        : null;
  }

  private static JsonArray texts(JsonElement value) {
    JsonArray texts = new JsonArray();
    if (value != null && value.isJsonArray()) {
      for (JsonElement element : value.getAsJsonArray()) {
        JsonElement text = text(element);
        if (text != null) {
          texts.add(text);
        }
      }
    }
    return texts;
  }

  /** The two lists of code and description, and nothing else that the stored summary holds. */
  private static JsonObject dataUse(JsonElement value) {
    JsonObject dataUse = new JsonObject();
    for (String list : DATA_USE_LISTS) {
      JsonArray terms = new JsonArray();
      if (read(value, list) instanceof JsonArray stored) {
        for (JsonElement element : stored) {
          JsonObject term = dataUseTerm(element);
          if (term.has("code")) {
            terms.add(term);
          }
        }
      }
      dataUse.add(list, terms);
    }
    return dataUse;
  }

  private static JsonObject dataUseTerm(JsonElement element) {
    JsonObject term = new JsonObject();
    for (String name : DATA_USE_TERM_FIELDS) {
      JsonElement text = text(read(element, name));
      if (text != null) {
        term.add(name, text);
      }
    }
    return term;
  }
}
