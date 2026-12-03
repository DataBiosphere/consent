package org.broadinstitute.consent.http.models;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
   *     sends a legacy id, which matches nothing here, so an unchanged access on such an entry is
   *     reported.
   */
  public static List<String> violations(List<Object> entries, List<Object> storedEntries) {
    if (entries == null) {
      return List.of();
    }
    Gson gson = GsonUtil.getInstance();
    Map<String, JsonElement> storedAccess = new HashMap<>();
    for (Object stored : storedEntries) {
      if (stored instanceof Map<?, ?> map) {
        String id = idText(gson.toJsonTree(map.get(WORKSPACE_ID)));
        if (id != null) {
          storedAccess.putIfAbsent(id, gson.toJsonTree(map.get(ACCESS)));
        }
      }
    }
    List<String> violations = new ArrayList<>();
    for (int i = 0; i < entries.size(); i++) {
      if (!(entries.get(i) instanceof Map<?, ?> map)) {
        continue;
      }
      String id = idText(gson.toJsonTree(map.get(WORKSPACE_ID)));
      // Claimed even when this entry sends no access, so a later copy of the id cannot use it.
      JsonElement stored = id == null ? null : storedAccess.remove(id);
      JsonElement sent = gson.toJsonTree(map.get(ACCESS));
      if (!isBlank(sent) && !sent.equals(stored)) {
        violations.add(violation(i));
      }
    }
    return violations;
  }

  /** The message for the workspace entry at one position of the list. */
  public static String violation(int position) {
    return "%s[%d].%s: %s".formatted(StudyAssets.WORKSPACES, position, ACCESS, MESSAGE);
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
