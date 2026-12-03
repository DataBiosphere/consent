package org.broadinstitute.consent.http.models;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import org.broadinstitute.consent.http.util.gson.GsonUtil;

/**
 * The free-text {@code access} of a workspace entry, which {@code accessManagement} supersedes. A
 * stored value stays readable, but a client can no longer set a new one.
 */
public final class WorkspaceAccess {

  public static final String ACCESS = "access";
  public static final String MESSAGE =
      "is read-only and cannot be set or changed; use " + AssetDataUse.ACCESS_MANAGEMENT;

  private static final String WORKSPACE_ID = "workspaceId";
  // As StudyAssetRecordSync#rowId reads a string id.
  private static final Pattern ROW_ID = Pattern.compile("[1-9]\\d{0,9}");
  private static final BigDecimal MAX_ROW_ID = BigDecimal.valueOf(Integer.MAX_VALUE);
  private static final int MAX_ID_EXPONENT = 100;

  private WorkspaceAccess() {}

  /**
   * One message for each workspace entry that sets or changes {@code access}. Never throws.
   *
   * <p>An entry passes when its {@code access} is absent, blank, or equal to the {@code access} of
   * the stored entry with the same {@code workspaceId}. The old registration form sent an empty
   * string on each new workspace, so a blank value reads as absent.
   *
   * @param entries The workspace entries as sent, or null when the request has none
   * @param storedEntries The study's workspace entries as stored; empty for a new study. Each
   *     stored entry excuses one sent entry, as one row takes one entry when the list is saved, so
   *     a repeated id does not copy a stored value onto a new entry.
   *     <p>Entries are matched by the stored id only. A form opened before the server assigned ids
   *     sends a legacy id, which matches nothing here but which the save still matches to its row.
   *     So when the study has rows, a text access on an entry with such an id is not judged here:
   *     the save compares it with the row it claims, under the study lock, and rejects it there.
   *     The save makes no such check for a study with no rows, so there every entry is judged here.
   */
  public static List<String> violations(List<Object> entries, List<Object> storedEntries) {
    if (entries == null) {
      return List.of();
    }
    Gson gson = GsonUtil.getInstance();
    Stored stored = Stored.of(storedEntries, gson);
    List<String> violations = new ArrayList<>();
    for (int i = 0; i < entries.size(); i++) {
      if (!(entries.get(i) instanceof Map<?, ?> map)) {
        continue;
      }
      JsonElement rawId = gson.toJsonTree(map.get(WORKSPACE_ID));
      String id = idText(rawId);
      // Claimed even when this entry sends no access, so a later copy of the id cannot use it.
      JsonElement storedValue = id == null ? null : stored.access().remove(id);
      JsonElement sent = gson.toJsonTree(map.get(ACCESS));
      boolean leftToTheSave = stored.hasRows() && isText(sent) && isLegacyId(rawId);
      if (!isBlank(sent) && !sent.equals(storedValue) && !leftToTheSave) {
        violations.add(violation(i));
      }
    }
    return violations;
  }

  /**
   * The stored entries, read for the comparison.
   *
   * @param access Each stored id's access, by the id's text
   * @param hasRows Whether the study has workspace rows. The save writes a row id onto each stored
   *     entry, so one stored id in row-id form shows that the study has rows, and with them the
   *     save's own check. A list stored before the save assigned ids holds none: the deploy check
   *     of study-asset-records-plan.md proved that no client id was in row-id form.
   */
  private record Stored(Map<String, JsonElement> access, boolean hasRows) {
    static Stored of(List<Object> storedEntries, Gson gson) {
      Map<String, JsonElement> access = new HashMap<>();
      boolean hasRows = false;
      for (Object stored : storedEntries) {
        if (stored instanceof Map<?, ?> map) {
          JsonElement rawId = gson.toJsonTree(map.get(WORKSPACE_ID));
          String id = idText(rawId);
          if (id != null) {
            hasRows |= isRowId(rawId);
            access.putIfAbsent(id, gson.toJsonTree(map.get(ACCESS)));
          }
        }
      }
      return new Stored(access, hasRows);
    }
  }

  /** The message for the workspace entry at one position of the list. */
  public static String violation(int position) {
    return "%s[%d].%s: %s".formatted(StudyAssets.WORKSPACES, position, ACCESS, MESSAGE);
  }

  private static boolean isText(JsonElement value) {
    return value.isJsonPrimitive() && value.getAsJsonPrimitive().isString();
  }

  /** An id that is not in row-id form, so that it can be a row's legacy key. */
  private static boolean isLegacyId(JsonElement id) {
    return idText(id) != null && !isRowId(id);
  }

  /**
   * Whether an id is in row-id form, as StudyAssetRecordSync#rowId reads it: a JSON number with a
   * whole value from 1 to 2147483647, or a string of plain digits with no leading zero in that
   * range.
   */
  private static boolean isRowId(JsonElement id) {
    if (!id.isJsonPrimitive()) {
      return false;
    }
    JsonPrimitive value = id.getAsJsonPrimitive();
    if (value.isString()) {
      String text = value.getAsString();
      return ROW_ID.matcher(text).matches() && Long.parseLong(text) <= Integer.MAX_VALUE;
    }
    if (!value.isNumber()) {
      return false;
    }
    try {
      BigDecimal number = new BigDecimal(value.getAsString());
      return number.signum() > 0
          && number.compareTo(MAX_ROW_ID) <= 0
          && number.stripTrailingZeros().scale() <= 0;
    } catch (NumberFormatException _) {
      return false;
    }
  }

  /** Whether an {@code access} value reads as absent: missing, null, or a string of spaces. */
  public static boolean isBlank(JsonElement access) {
    return access == null
        || access.isJsonNull()
        || (access.isJsonPrimitive()
            && access.getAsJsonPrimitive().isString()
            && access.getAsString().isBlank());
  }

  /**
   * An id as text, so that 5, 5.0 and "5" name the same entry: stored ids are numbers, which Gson
   * reads back as doubles, and a client can send a number or a string.
   */
  private static String idText(JsonElement id) {
    if (!id.isJsonPrimitive()) {
      return null;
    }
    JsonPrimitive value = id.getAsJsonPrimitive();
    if (value.isString()) {
      return value.getAsString().isBlank() ? null : value.getAsString();
    }
    if (!value.isNumber()) {
      return null;
    }
    try {
      BigDecimal number = new BigDecimal(value.getAsString()).stripTrailingZeros();
      // A fraction or a very large exponent is no id, and its plain text can exhaust memory.
      if (number.scale() > 0 || number.scale() < -MAX_ID_EXPONENT) {
        return null;
      }
      return number.toPlainString();
    } catch (NumberFormatException _) {
      return null;
    }
  }
}
