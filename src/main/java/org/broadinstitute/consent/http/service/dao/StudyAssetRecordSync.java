package org.broadinstitute.consent.http.service.dao;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.NotFoundException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.commons.lang3.StringUtils;
import org.broadinstitute.consent.http.db.AssetCatalogDAO;
import org.broadinstitute.consent.http.db.StudyAssetRecordDAO;
import org.broadinstitute.consent.http.db.StudyDAO;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.models.StoredStudyProperty;
import org.broadinstitute.consent.http.models.StudyAssetKey;
import org.broadinstitute.consent.http.models.StudyAssets;
import org.broadinstitute.consent.http.models.StudyBiospecimenRecord;
import org.broadinstitute.consent.http.models.StudyModelRecord;
import org.broadinstitute.consent.http.models.StudyProperty;
import org.broadinstitute.consent.http.models.StudyWorkspaceRecord;
import org.broadinstitute.consent.http.models.WorkspaceAccess;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.broadinstitute.consent.http.util.NulCharacters;
import org.jdbi.v3.core.Handle;

/**
 * Keeps a study's asset rows in step with the asset lists its registration stores, and writes each
 * row's id back into the entry it belongs to.
 *
 * <p>Entries are edited as a {@link JsonElement} tree and never mapped to a typed class, so unknown
 * client keys and the exact text of every number survive the write-back.
 */
public class StudyAssetRecordSync implements ConsentLogger {

  private static final String BIOSPECIMEN_ID = "biospecimenId";
  private static final String SAMPLE_ID = "sampleId";
  private static final String DUOS_IDENTIFIER = "duosIdentifier";
  private static final Pattern ROW_ID = Pattern.compile("[1-9]\\d{0,9}");
  private static final BigDecimal MAX_ROW_ID = BigDecimal.valueOf(Integer.MAX_VALUE);
  // Code points, as SQL counts them; at 4 bytes each this fits the legacy_key index's row limit.
  private static final int MAX_LEGACY_KEY_LENGTH = 255;

  private static final List<AssetType<?>> TYPES =
      List.of(
          new AssetType<>(
              StudyAssets.MODELS,
              "modelId",
              (id, studyId, legacyKey, f) ->
                  new StudyModelRecord(
                      id,
                      studyId,
                      legacyKey,
                      f.text("name"),
                      f.text("description"),
                      f.text("url"),
                      f.texts("cloud"),
                      f.text("format"),
                      f.text("license"),
                      f.texts("trainedOnDatasets"),
                      f.object("maintainer"),
                      f.texts("tags"),
                      f.text("accessManagement"),
                      f.object("dataUse"),
                      null,
                      null,
                      null),
              StudyAssetRecordDAO::findLiveModels,
              StudyAssetRecordDAO::findUsedModelLegacyKeys,
              StudyAssetRecordDAO::insertModels,
              StudyAssetRecordDAO::updateModels,
              StudyAssetRecordDAO::retireModelsExcept,
              AssetCatalogDAO::insertModelEntries),
          new AssetType<>(
              StudyAssets.WORKSPACES,
              "workspaceId",
              (id, studyId, legacyKey, f) ->
                  new StudyWorkspaceRecord(
                      id,
                      studyId,
                      legacyKey,
                      f.text("name"),
                      f.text("platform"),
                      f.text("url"),
                      f.texts("cloud"),
                      f.text("description"),
                      f.texts("tools"),
                      f.text("access"),
                      f.texts("tags"),
                      f.text("accessManagement"),
                      f.object("dataUse"),
                      null,
                      null,
                      null),
              StudyAssetRecordDAO::findLiveWorkspaces,
              StudyAssetRecordDAO::findUsedWorkspaceLegacyKeys,
              StudyAssetRecordDAO::insertWorkspaces,
              StudyAssetRecordDAO::updateWorkspaces,
              StudyAssetRecordDAO::retireWorkspacesExcept,
              AssetCatalogDAO::insertWorkspaceEntries),
          new AssetType<>(
              StudyAssets.BIOSPECIMENS,
              BIOSPECIMEN_ID,
              (id, studyId, legacyKey, f) -> {
                Fields interval = f.nested("postMortemInterval");
                return new StudyBiospecimenRecord(
                    id,
                    studyId,
                    legacyKey,
                    nonBlank(f.text(SAMPLE_ID)),
                    f.text("donorId"),
                    f.text("specimenType"),
                    f.text("preservationMethod"),
                    f.text("preservationDetails"),
                    f.text("dateOfCollection"),
                    interval.number("value"),
                    interval.text("unit"),
                    f.text("sex"),
                    f.number("age"),
                    f.text("race"),
                    f.text("countryOfOrigin"),
                    f.texts("extractedDiagnoses"),
                    f.text("pathology"),
                    f.text("organization"),
                    f.text("sourceSite"),
                    f.text("optionalDataUse"),
                    null,
                    null,
                    null);
              },
              StudyAssetRecordDAO::findLiveBiospecimens,
              StudyAssetRecordDAO::findUsedBiospecimenLegacyKeys,
              StudyAssetRecordDAO::insertBiospecimens,
              StudyAssetRecordDAO::updateBiospecimens,
              StudyAssetRecordDAO::retireBiospecimensExcept,
              AssetCatalogDAO::insertBiospecimenEntries));

  /**
   * Syncs every asset type against the properties a registration write just stored, then stores
   * each list again with its ids. A type with no property has all of its live rows retired, since a
   * registration write replaces every property.
   */
  public void syncRegistration(Handle handle, Integer studyId, List<StudyProperty> props) {
    Daos daos = new Daos(handle);
    StudyDAO studyDAO = handle.attach(StudyDAO.class);
    for (AssetType<?> type : TYPES) {
      Optional<JsonElement> stored =
          props.stream()
              .filter(p -> type.key().equals(p.getKey()) && p.getValue() != null)
              .findFirst()
              .map(p -> JsonParser.parseString(p.getValue().toString()));
      if (stored.isPresent() && !stored.get().isJsonArray()) {
        logWarn(
            "Study %d: %s is not a list, so its rows were left as they are"
                .formatted(studyId, type.key()));
        continue;
      }
      JsonArray entries = stored.map(JsonElement::getAsJsonArray).orElseGet(JsonArray::new);
      sync(daos, studyId, type, entries, true);
      if (stored.isPresent()) {
        studyDAO.updateStudyProperty(
            studyId, type.key(), PropertyType.Json.toString(), entries.toString());
      }
    }
  }

  /**
   * Syncs a study from the lists it stores, for one whose lists changed while the sync was off.
   * Locks the study row first, so a registration write cannot commit between the read and the
   * write-back. A list found only in the legacy {@code assets} object moves to its own property, as
   * a registration write would move it, so the ids land where later reads find them.
   */
  public void syncStudy(Handle handle, Integer studyId) {
    if (!handle.isInTransaction()) {
      throw new IllegalStateException("syncStudy must run in a transaction to hold the lock");
    }
    Daos daos = new Daos(handle);
    StudyAssetRecordDAO dao = daos.records();
    StudyDAO studyDAO = handle.attach(StudyDAO.class);
    if (dao.lockStudy(studyId).isEmpty()) {
      throw new NotFoundException("Study with ID %d does not exist.".formatted(studyId));
    }
    List<StoredStudyProperty> props = dao.findStudyProperties(studyId);
    // As StudyAssets reads it: the first assets row in any case that holds a non-empty object.
    Optional<StoredStudyProperty> assetsProp =
        props.stream()
            .filter(p -> StudyAssets.ASSETS.equalsIgnoreCase(p.key()))
            .filter(p -> parse(p) instanceof JsonObject object && !object.isEmpty())
            .findFirst();
    JsonObject legacy = assetsProp.map(p -> parse(p).getAsJsonObject()).orElseGet(JsonObject::new);
    boolean movedAny = false;
    for (AssetType<?> type : TYPES) {
      List<StoredStudyProperty> promoted =
          props.stream().filter(p -> type.key().equalsIgnoreCase(p.key())).toList();
      // As StudyAssets reads it: the first row in any case that holds a list.
      Optional<StoredStudyProperty> list =
          promoted.stream().filter(p -> parse(p) instanceof JsonArray).findFirst();
      if (list.isPresent()) {
        syncStored(daos, studyId, type, list.get());
      } else if (!promoted.isEmpty()) {
        logWarn(
            "Study %d: %s is not a list, so its rows were left as they are"
                .formatted(studyId, type.key()));
      } else {
        movedAny |= moveLegacyList(daos, studyDAO, studyId, type, legacy);
      }
    }
    if (movedAny) {
      Integer assetsId = assetsProp.orElseThrow().studyPropertyId();
      if (legacy.isEmpty()) {
        dao.deleteStudyProperty(assetsId);
      } else {
        dao.updateStudyPropertyValue(assetsId, legacy.toString());
      }
    }
  }

  private void syncStored(
      Daos daos, Integer studyId, AssetType<?> type, StoredStudyProperty stored) {
    JsonArray list = parse(stored).getAsJsonArray();
    String before = list.toString();
    sync(daos, studyId, type, list, false);
    if (!list.toString().equals(before)) {
      daos.records().updateStudyPropertyValue(stored.studyPropertyId(), list.toString());
    }
  }

  /**
   * Syncs a type with no property of its own from the legacy object, moving its list to its own
   * property. As StudyAssets reads it, only the first key in any case counts, and only as a list.
   *
   * @return whether a list was moved out of {@code legacy}
   */
  private boolean moveLegacyList(
      Daos daos, StudyDAO studyDAO, Integer studyId, AssetType<?> type, JsonObject legacy) {
    Optional<String> legacyKey =
        legacy.keySet().stream()
            .filter(type.key()::equalsIgnoreCase)
            .findFirst()
            .filter(key -> legacy.get(key).isJsonArray());
    JsonArray entries =
        legacyKey.map(key -> legacy.remove(key).getAsJsonArray()).orElseGet(JsonArray::new);
    sync(daos, studyId, type, entries, false);
    legacyKey.ifPresent(
        key ->
            studyDAO.insertStudyProperty(
                studyId, type.key(), PropertyType.Json.toString(), entries.toString()));
    return legacyKey.isPresent();
  }

  private static JsonElement parse(StoredStudyProperty prop) {
    try {
      return JsonParser.parseString(prop.value());
    } catch (JsonParseException e) {
      return null;
    }
  }

  /**
   * @param registrationWrite Whether the entries come from a client. A sync of the lists a study
   *     already stores must take them as they are, so only a registration write is checked.
   */
  private <R> void sync(
      Daos daos, Integer studyId, AssetType<R> type, JsonArray entries, boolean registrationWrite) {
    StudyAssetRecordDAO dao = daos.records();
    LiveRows live = new LiveRows(type.findLive().apply(dao, studyId));
    if (live.ids.isEmpty() && entries.isEmpty()) {
      return;
    }
    Set<String> usedLegacyKeys = new HashSet<>(type.findUsedLegacyKeys().apply(dao, studyId));
    boolean biospecimens = type.key().equals(StudyAssets.BIOSPECIMENS);
    Map<Integer, String> rowSampleIds =
        biospecimens ? dao.findLiveBiospecimenSampleIds(studyId) : Map.of();
    RowAccess rowAccess = RowAccess.of(type, dao, studyId, registrationWrite, live);
    Map<String, Long> idCounts =
        entries.asList().stream()
            .filter(JsonElement::isJsonObject)
            .map(JsonElement::getAsJsonObject)
            .map(entry -> idText(entry.get(type.idKey())))
            .filter(Objects::nonNull)
            .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));

    Writes<R> writes = new Writes<>();
    for (int i = 0; i < entries.size(); i++) {
      if (!entries.get(i).isJsonObject()) {
        continue;
      }
      JsonObject entry = entries.get(i).getAsJsonObject();
      // An identifier comes from the catalog, never from a client.
      entry.remove(DUOS_IDENTIFIER);
      JsonElement id = entry.get(type.idKey());
      Integer match = live.claim(id);
      if (biospecimens) {
        settleSampleId(entry, rowId(id), match, rowSampleIds.get(match), i);
      }
      rowAccess.settle(entry, match, i);
      Fields fields = new Fields(entry);
      if (match != null) {
        writes.update(entry, match, type.toRecord().build(match, studyId, null, fields));
      } else {
        String legacyKey = legacyKey(id, idCounts, usedLegacyKeys);
        writes.insert(entry, type.toRecord().build(null, studyId, legacyKey, fields));
      }
      if (!fields.wrongType.isEmpty()) {
        logWarn(
            "Study %d: %s entry %d stored null for %s, which had the wrong type"
                .formatted(studyId, type.key(), i, fields.wrongType));
      }
    }
    writes.apply(daos, studyId, type);
  }

  /**
   * A new row keeps its client id as a legacy key only when no other row or entry shares it. An id
   * holding a NUL character or an unpaired surrogate, which Postgres text cannot store, keeps none.
   */
  private static String legacyKey(
      JsonElement id, Map<String, Long> idCounts, Set<String> usedLegacyKeys) {
    String text = idText(id);
    return rowId(id) == null
            && text != null
            && idCounts.get(text) == 1
            && !usedLegacyKeys.contains(text)
            && text.codePoints()
                .noneMatch(c -> c == 0 || Character.getType(c) == Character.SURROGATE)
            && text.codePointCount(0, text.length()) <= MAX_LEGACY_KEY_LENGTH
        ? text
        : null;
  }

  /**
   * A workspace's free-text access is read-only. An entry of a registration write that sends none,
   * or a blank one, keeps the text of the row it claims, so an edit cannot erase it. One that sends
   * any other text than its row's is rejected: the row is the one this write claims under the study
   * lock, so an entry that claims none, such as a second entry with an id already claimed, cannot
   * carry a stored value onto a new row. The registration validator makes the same check earlier,
   * against the stored list, but it cannot match a stale form's legacy id and does not hold the
   * lock.
   *
   * <p>A value that is not text is left to the validator. It is never stored in the row.
   *
   * @param byRow The non-blank access of each live workspace row; null when there is nothing to
   *     settle. That is so for every other type, and for a sync of lists already stored, which
   *     changes and rejects nothing so that a data fix can clear or change the text. It is also so
   *     for a study with no live rows, which is new or was stored before the sync existed: the
   *     validator alone judges its entries.
   */
  private record RowAccess(Map<Integer, String> byRow) {

    static RowAccess of(
        AssetType<?> type,
        StudyAssetRecordDAO dao,
        Integer studyId,
        boolean registrationWrite,
        LiveRows live) {
      boolean settles =
          registrationWrite && type.key().equals(StudyAssets.WORKSPACES) && !live.ids.isEmpty();
      return new RowAccess(settles ? dao.findLiveWorkspaceAccess(studyId) : null);
    }

    void settle(JsonObject entry, Integer match, int position) {
      if (byRow == null) {
        return;
      }
      String rowAccess = match == null ? null : byRow.get(match);
      JsonElement sent = entry.get(WorkspaceAccess.ACCESS);
      if (WorkspaceAccess.isBlank(sent)) {
        if (rowAccess != null) {
          entry.addProperty(WorkspaceAccess.ACCESS, rowAccess);
        }
      } else if (sent.isJsonPrimitive()
          && sent.getAsJsonPrimitive().isString()
          && !NulCharacters.stripFrom(sent.getAsString()).equals(rowAccess)) {
        throw new BadRequestException(WorkspaceAccess.violation(position));
      }
    }
  }

  /** Decision 12 of study-asset-records-plan.md: a biospecimen's own id lives in sampleId. */
  private static void settleSampleId(
      JsonObject entry, Integer rowId, Integer match, String rowSampleId, int position) {
    JsonElement sample = entry.get(SAMPLE_ID);
    // A sampleId of another type cannot be stored, so it must not block the copy or the 400.
    boolean absent = !isTextOrNumber(sample);
    if (!absent && !isBlankString(sample)) {
      if (sample.getAsJsonPrimitive().isNumber()) {
        entry.addProperty(SAMPLE_ID, sample.getAsString());
      }
      return;
    }
    String original = copyableId(entry.get(BIOSPECIMEN_ID));
    if (original != null) {
      entry.addProperty(SAMPLE_ID, original);
    } else if (rowId != null && match == null) {
      throw new BadRequestException(
          "Biospecimen at index %d: biospecimenId is server-assigned; send the sample id in sampleId"
              .formatted(position));
    } else if (absent && rowSampleId != null) {
      entry.addProperty(SAMPLE_ID, rowSampleId);
    }
  }

  /** A non-blank string, or a whole number as plain digits, that is not in row-id form. */
  private static String copyableId(JsonElement id) {
    if (id == null || !id.isJsonPrimitive() || rowId(id) != null) {
      return null;
    }
    JsonPrimitive value = id.getAsJsonPrimitive();
    if (value.isString()) {
      return nonBlank(value.getAsString());
    }
    BigDecimal number = decimal(value);
    return number != null && number.stripTrailingZeros().scale() <= 0
        ? number.toBigIntegerExact().toString()
        : null;
  }

  /**
   * The row id an asset id names: a JSON number with a whole value from 1 to 2147483647, or a
   * string of plain digits with no leading zero in that range. Matches the SQL function {@code
   * asset_id_in_row_form}.
   */
  static Integer rowId(JsonElement id) {
    if (id == null || !id.isJsonPrimitive()) {
      return null;
    }
    JsonPrimitive value = id.getAsJsonPrimitive();
    if (value.isString()) {
      String text = value.getAsString();
      return ROW_ID.matcher(text).matches() && Long.parseLong(text) <= Integer.MAX_VALUE
          ? Integer.valueOf(text)
          : null;
    }
    BigDecimal number = decimal(value);
    return number != null
            && number.signum() > 0
            && number.compareTo(MAX_ROW_ID) <= 0
            && number.stripTrailingZeros().scale() <= 0
        ? number.intValueExact()
        : null;
  }

  /** An id's text for matching and keeping as a legacy key: a non-blank string or a number. */
  private static String idText(JsonElement id) {
    if (id == null || !id.isJsonPrimitive()) {
      return null;
    }
    JsonPrimitive value = id.getAsJsonPrimitive();
    return value.isString() || value.isNumber() ? nonBlank(value.getAsString()) : null;
  }

  /** A number's value, or null for a non-number or one whose exponent Gson will not parse. */
  private static BigDecimal decimal(JsonPrimitive value) {
    try {
      return value.isNumber() ? value.getAsBigDecimal() : null;
    } catch (NumberFormatException e) {
      return null;
    }
  }

  private static boolean isTextOrNumber(JsonElement value) {
    return value != null
        && value.isJsonPrimitive()
        && (value.getAsJsonPrimitive().isString() || value.getAsJsonPrimitive().isNumber());
  }

  private static boolean isBlankString(JsonElement value) {
    return value.getAsJsonPrimitive().isString() && value.getAsString().isBlank();
  }

  private static String nonBlank(String value) {
    return StringUtils.isBlank(value) ? null : value;
  }

  /** The study row lock keeps a matched row live, so any other count is a bug. */
  static void requireAllLive(int[] updateCounts, Integer studyId, String key) {
    if (Arrays.stream(updateCounts).anyMatch(count -> count != 1)) {
      throw new IllegalStateException(
          "Study %d: a matched %s row was not live".formatted(studyId, key));
    }
  }

  /** A type's live rows, each of which one entry per write can claim. */
  private static final class LiveRows {

    private final Set<Integer> ids = new HashSet<>();
    private final Map<String, Integer> byLegacyKey = new HashMap<>();
    private final Set<Integer> claimed = new HashSet<>();

    LiveRows(List<StudyAssetKey> rows) {
      for (StudyAssetKey row : rows) {
        ids.add(row.id());
        if (row.legacyKey() != null) {
          byLegacyKey.put(row.legacyKey(), row.id());
        }
      }
    }

    /** The unclaimed live row an id names, by row id or by legacy key, now claimed. */
    Integer claim(JsonElement id) {
      Integer rowId = rowId(id);
      // A legacy key is never in row-id form, so a row-form id can only name a row id.
      if (rowId != null) {
        return ids.contains(rowId) && claimed.add(rowId) ? rowId : null;
      }
      Integer match = byLegacyKey.get(idText(id));
      return match != null && claimed.add(match) ? match : null;
    }
  }

  /** The row writes one sync makes, and the entries that get each row's id. */
  private static final class Writes<R> {

    private final List<JsonObject> matched = new ArrayList<>();
    private final List<Integer> matchedIds = new ArrayList<>();
    private final List<R> updates = new ArrayList<>();
    private final List<JsonObject> added = new ArrayList<>();
    private final List<R> inserts = new ArrayList<>();

    void update(JsonObject entry, Integer id, R row) {
      matched.add(entry);
      matchedIds.add(id);
      updates.add(row);
    }

    void insert(JsonObject entry, R row) {
      added.add(entry);
      inserts.add(row);
    }

    void apply(Daos daos, Integer studyId, AssetType<R> type) {
      StudyAssetRecordDAO dao = daos.records();
      if (!updates.isEmpty()) {
        requireAllLive(type.update().apply(dao, updates), studyId, type.key());
      }
      List<Integer> newIds = inserts.isEmpty() ? List.of() : type.insert().apply(dao, inserts);
      if (!newIds.isEmpty()) {
        type.insertEntries().accept(daos.catalog(), newIds);
      }
      List<Integer> keepIds = new ArrayList<>(matchedIds);
      keepIds.addAll(newIds);
      type.retire().apply(dao, studyId, keepIds);
      for (int i = 0; i < matched.size(); i++) {
        matched.get(i).addProperty(type.idKey(), matchedIds.get(i));
      }
      for (int i = 0; i < added.size(); i++) {
        added.get(i).addProperty(type.idKey(), newIds.get(i));
      }
    }
  }

  /** Reads an entry's fields for their columns. A value of the wrong type reads as null. */
  private static final class Fields {

    private final JsonObject entry;
    private final String prefix;
    private final List<String> wrongType;

    Fields(JsonObject entry) {
      this(entry, "", new ArrayList<>());
    }

    private Fields(JsonObject entry, String prefix, List<String> wrongType) {
      this.entry = entry;
      this.prefix = prefix;
      this.wrongType = wrongType;
    }

    String text(String key) {
      JsonElement value = present(key);
      if (value == null) {
        return null;
      }
      return value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
          ? NulCharacters.stripFrom(value.getAsString())
          : wrong(key);
    }

    @SuppressWarnings("java:S1168") // An absent list stores NULL, not an empty array.
    List<String> texts(String key) {
      JsonElement value = present(key);
      if (value == null) {
        return null;
      }
      // Older entries hold a lone string; keep it as a one-item list rather than drop it.
      if (value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
        return List.of(NulCharacters.stripFrom(value.getAsString()));
      }
      if (!value.isJsonArray()
          || !value.getAsJsonArray().asList().stream()
              .allMatch(e -> e.isJsonPrimitive() && e.getAsJsonPrimitive().isString())) {
        return wrong(key);
      }
      return value.getAsJsonArray().asList().stream()
          .map(e -> NulCharacters.stripFrom(e.getAsString()))
          .toList();
    }

    String object(String key) {
      JsonElement value = present(key);
      if (value == null) {
        return null;
      }
      return value.isJsonObject() ? NulCharacters.stripFromJsonText(value.toString()) : wrong(key);
    }

    BigDecimal number(String key) {
      JsonElement value = present(key);
      if (value == null) {
        return null;
      }
      BigDecimal number = value.isJsonPrimitive() ? decimal(value.getAsJsonPrimitive()) : null;
      return number != null ? number : wrong(key);
    }

    /** The fields of a nested object; one of the wrong type reads as an empty object. */
    Fields nested(String key) {
      JsonElement value = present(key);
      if (value != null && !value.isJsonObject()) {
        wrong(key);
      }
      JsonObject object =
          value != null && value.isJsonObject() ? value.getAsJsonObject() : new JsonObject();
      return new Fields(object, prefix + key + ".", wrongType);
    }

    private JsonElement present(String key) {
      JsonElement value = entry.get(key);
      return value == null || value.isJsonNull() ? null : value;
    }

    private <T> T wrong(String key) {
      wrongType.add(prefix + key);
      return null;
    }
  }

  @FunctionalInterface
  private interface RecordBuilder<R> {
    R build(Integer id, Integer studyId, String legacyKey, Fields fields);
  }

  @FunctionalInterface
  private interface Retire {
    int apply(StudyAssetRecordDAO dao, Integer studyId, List<Integer> keepIds);
  }

  private record AssetType<R>(
      String key,
      String idKey,
      RecordBuilder<R> toRecord,
      BiFunction<StudyAssetRecordDAO, Integer, List<StudyAssetKey>> findLive,
      BiFunction<StudyAssetRecordDAO, Integer, List<String>> findUsedLegacyKeys,
      BiFunction<StudyAssetRecordDAO, List<R>, List<Integer>> insert,
      BiFunction<StudyAssetRecordDAO, List<R>, int[]> update,
      Retire retire,
      BiConsumer<AssetCatalogDAO, List<Integer>> insertEntries) {}

  /** The DAOs one sync writes through, attached to the caller's handle. */
  private record Daos(StudyAssetRecordDAO records, AssetCatalogDAO catalog) {
    Daos(Handle handle) {
      this(handle.attach(StudyAssetRecordDAO.class), handle.attach(AssetCatalogDAO.class));
    }
  }
}
