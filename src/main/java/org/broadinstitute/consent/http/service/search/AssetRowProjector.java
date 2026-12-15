package org.broadinstitute.consent.http.service.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.math.BigInteger;
import java.util.Optional;
import java.util.Set;
import org.broadinstitute.consent.http.models.dataset_registration_v1.ConsentGroup.AccessManagement;

/**
 * Builds a response row of the {@code assets} view from one entry of an asset list of a search
 * document. An entry is a free-form map, so the row copies only the fields of {@link
 * AssetRowField}, and each as a value of its kind. A value of a different kind is left out.
 *
 * <p>A field without a value is absent from the row. The {@code dataUse} of a model or workspace
 * row is the exception and is always present (typed search contract, section 7).
 */
public final class AssetRowProjector {

  /** The asset types whose row key is the record id. An entry without that id is not a row. */
  private static final Set<SearchAssetType> KEYED_BY_ID =
      Set.of(SearchAssetType.MODELS, SearchAssetType.WORKSPACES, SearchAssetType.BIOSPECIMENS);

  private static final String NAME = "name";

  private AssetRowProjector() {}

  /**
   * The row of the entry at the position in the asset list of the type. The document does not
   * change.
   *
   * @param position The position of the entry in the list, from 0
   * @return Empty if the list has no object at the position, for a model, workspace, or biospecimen
   *     entry without a record id from 1 to 2147483647 (assets document, section 1), and for a
   *     document without a study id, which each row must have
   */
  public static Optional<JsonObject> project(
      SearchAssetType assetType, JsonObject document, int position) {
    JsonElement study = document.get("study");
    JsonElement list = DatasetRowProjector.read(study, "assets", assetType.sourceList());
    if (!(list instanceof JsonArray entries)
        || position < 0
        || position >= entries.size()
        || !(entries.get(position) instanceof JsonObject entry)) {
      return Optional.empty();
    }
    String assetKey = "pos:" + position;
    if (KEYED_BY_ID.contains(assetType)) {
      // The record id is the first field of the three types.
      String idField = AssetRowField.of(assetType).getFirst().source();
      JsonElement id = DatasetRowProjector.integer(entry.get(idField));
      if (id == null || !recordId(id.getAsBigInteger())) {
        return Optional.empty();
      }
      assetKey = "id:" + id.getAsBigInteger();
    }
    JsonElement studyId = DatasetRowProjector.integer(DatasetRowProjector.read(study, "studyId"));
    if (studyId == null) {
      return Optional.empty();
    }
    JsonObject row = new JsonObject();
    row.add("studyId", studyId);
    add(row, "studyName", DatasetRowProjector.text(DatasetRowProjector.read(study, "studyName")));
    row.addProperty("assetKey", assetKey);
    for (AssetRowField field : AssetRowField.of(assetType)) {
      JsonElement stored = DatasetRowProjector.read(entry, field.source().split("\\."));
      JsonElement value = typed(field.kind(), stored);
      if (value != null) {
        DatasetRowProjector.write(row, field.name().split("\\."), value);
      }
    }
    return Optional.of(row);
  }

  /** The record id rule of the writer ({@code StudyAssetIdentifiers}). */
  private static boolean recordId(BigInteger id) {
    return id.signum() > 0 && id.bitLength() < Integer.SIZE;
  }

  private static void add(JsonObject row, String name, JsonElement value) {
    if (value != null) {
      row.add(name, value);
    }
  }

  /** A new value of the kind, or null when the entry has no value of that kind. */
  private static JsonElement typed(AssetRowField.Kind kind, JsonElement value) {
    return switch (kind) {
      case INTEGER -> DatasetRowProjector.integer(value);
      case NUMBER ->
          value instanceof JsonPrimitive p && p.isNumber()
              ? new JsonPrimitive(p.getAsBigDecimal())
              : null;
      case TEXT -> DatasetRowProjector.text(value);
      case BOOLEAN ->
          value instanceof JsonPrimitive p && p.isBoolean()
              ? new JsonPrimitive(p.getAsBoolean())
              : null;
      case TEXTS -> texts(value);
      case ACCESS_MANAGEMENT -> {
        JsonElement text = DatasetRowProjector.text(value);
        yield text != null && accessManagement(text.getAsString()) ? text : null;
      }
      case DATA_USE -> DatasetRowProjector.dataUse(value);
      case NAMES -> names(value);
    };
  }

  /** Whether the text is a value that consent accepts for the access management of an asset. */
  private static boolean accessManagement(String text) {
    try {
      AccessManagement.fromValue(text);
      return true;
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /** One text or a list of texts, as stored. The browser wraps one text in a list. */
  private static JsonElement texts(JsonElement value) {
    if (value != null && value.isJsonArray()) {
      JsonArray texts = DatasetRowProjector.texts(value);
      return texts.isEmpty() ? null : texts;
    }
    return DatasetRowProjector.text(value);
  }

  /** A list of objects that each have the name only. */
  private static JsonElement names(JsonElement value) {
    JsonArray names = new JsonArray();
    if (value instanceof JsonArray stored) {
      for (JsonElement element : stored) {
        JsonElement name = DatasetRowProjector.text(DatasetRowProjector.read(element, NAME));
        if (name != null) {
          JsonObject named = new JsonObject();
          named.add(NAME, name);
          names.add(named);
        }
      }
    }
    return names.isEmpty() ? null : names;
  }
}
