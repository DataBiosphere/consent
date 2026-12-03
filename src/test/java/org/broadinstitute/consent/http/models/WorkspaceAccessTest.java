package org.broadinstitute.consent.http.models;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WorkspaceAccessTest {

  private static final String VIOLATION_0 = "workspaces[0].access: " + WorkspaceAccess.MESSAGE;
  private static final String VIOLATION_1 = "workspaces[1].access: " + WorkspaceAccess.MESSAGE;

  // Gson reads a stored id back as a double.
  private static final List<Object> STORED =
      List.of(Map.of("workspaceId", 5.0, "name", "W", "access", "by request"));

  @Test
  void testNoEntriesHaveNoViolations() {
    assertTrue(WorkspaceAccess.violations(null, STORED).isEmpty());
    assertTrue(WorkspaceAccess.violations(List.of(), STORED).isEmpty());
    assertTrue(WorkspaceAccess.violations(Arrays.asList("text", 3, null), STORED).isEmpty());
  }

  @Test
  void testAbsentAccessIsAccepted() {
    Map<String, Object> explicitNull = new HashMap<>();
    explicitNull.put("workspaceId", 5);
    explicitNull.put("access", null);

    assertTrue(WorkspaceAccess.violations(List.of(Map.of("name", "new")), STORED).isEmpty());
    assertTrue(WorkspaceAccess.violations(List.of(Map.of("workspaceId", 5)), STORED).isEmpty());
    assertTrue(WorkspaceAccess.violations(List.of(explicitNull), STORED).isEmpty());
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "   ", "\t\n"})
  void testBlankAccessIsAccepted(String blank) {
    List<Object> entries =
        List.of(Map.of("name", "new", "access", blank), Map.of("workspaceId", 5, "access", blank));

    assertTrue(WorkspaceAccess.violations(entries, STORED).isEmpty());
    assertTrue(WorkspaceAccess.violations(entries, List.of()).isEmpty());
  }

  @Test
  void testTheStoredAccessSentBackIsAccepted() {
    for (Object id : List.of(5, 5.0, "5")) {
      List<Object> entries =
          List.of(Map.of("workspaceId", id, "name", "renamed", "access", "by request"));
      assertTrue(WorkspaceAccess.violations(entries, STORED).isEmpty(), "id " + id);
    }
  }

  // The plain text of such a number has up to two thousand million characters.
  @ParameterizedTest
  @ValueSource(strings = {"1e-2147483647", "1e2147483647", "1e-100000000", "5.5", "1e101"})
  void testANumberThatIsNoIdMatchesNoStoredEntry(String number) {
    Object id = new BigDecimal(number);
    List<Object> entries = List.of(Map.of("workspaceId", id, "name", "W", "access", "by request"));

    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(entries, entries));
    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(entries, List.of()));
  }

  @Test
  void testAWholeNumberWithAnExponentIsAnId() {
    List<Object> stored = List.of(Map.of("workspaceId", "500", "name", "W", "access", "open"));
    List<Object> entries =
        List.of(Map.of("workspaceId", new BigDecimal("5e2"), "name", "W", "access", "open"));

    assertTrue(WorkspaceAccess.violations(entries, stored).isEmpty());
  }

  @Test
  void testAccessOnANewEntryIsRejected() {
    List<Object> noId = List.of(Map.of("name", "new", "access", "by request"));
    List<Object> unknownId = List.of(Map.of("workspaceId", 6, "access", "by request"));

    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(noId, STORED));
    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(unknownId, STORED));
    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(noId, List.of()));
  }

  @Test
  void testChangedAccessIsRejected() {
    List<Object> changed = List.of(Map.of("workspaceId", 5, "access", "open to all"));
    List<Object> otherCase = List.of(Map.of("workspaceId", 5, "access", "By Request"));
    List<Object> notText = List.of(Map.of("workspaceId", 5, "access", 7));

    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(changed, STORED));
    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(otherCase, STORED));
    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(notText, STORED));
  }

  @Test
  void testAccessOnAStoredEntryThatHasNoneIsRejected() {
    List<Object> stored = List.of(Map.of("workspaceId", 5.0, "name", "W"));
    List<Object> entries = List.of(Map.of("workspaceId", 5, "access", "by request"));

    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(entries, stored));
  }

  @Test
  void testARepeatedIdUsesTheStoredAccessOnce() {
    List<Object> bothSend =
        List.of(
            Map.of("workspaceId", 5, "access", "by request"),
            Map.of("workspaceId", 5, "access", "by request"));
    List<Object> firstSendsNone =
        List.of(Map.of("workspaceId", 5), Map.of("workspaceId", 5, "access", "by request"));

    assertEquals(List.of(VIOLATION_1), WorkspaceAccess.violations(bothSend, STORED));
    assertEquals(List.of(VIOLATION_1), WorkspaceAccess.violations(firstSendsNone, STORED));
  }

  @Test
  void testEachEntryIsComparedWithItsOwnStoredEntry() {
    List<Object> stored =
        List.of(
            Map.of("workspaceId", 1.0, "access", "first"),
            Map.of("workspaceId", 2.0, "access", "second"));
    List<Object> reordered =
        List.of(
            Map.of("workspaceId", 2, "access", "second"),
            Map.of("workspaceId", 1, "access", "first"));
    List<Object> swapped =
        List.of(
            Map.of("workspaceId", 1, "access", "second"),
            Map.of("workspaceId", 2, "access", "first"));

    assertTrue(WorkspaceAccess.violations(reordered, stored).isEmpty());
    assertEquals(List.of(VIOLATION_0, VIOLATION_1), WorkspaceAccess.violations(swapped, stored));
  }

  /** A stale form's id can be a row's legacy key, which only the save can match. */
  @Test
  void testATextAccessOnALegacyIdIsLeftToTheSave() {
    List<Object> legacyId = List.of(Map.of("workspaceId", "u-1", "access", "by request"));
    List<Object> notText = List.of(Map.of("workspaceId", "u-1", "access", 7));
    List<Object> rowFormText = List.of(Map.of("workspaceId", "6", "access", "by request"));

    assertTrue(WorkspaceAccess.violations(legacyId, STORED).isEmpty());
    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(notText, STORED));
    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(rowFormText, STORED));
    // A study with no rows has none that the id can name, and the save does not check it.
    List<Object> storedBeforeTheSync = List.of(Map.of("workspaceId", "u-2", "access", "old"));
    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(legacyId, List.of()));
    assertEquals(List.of(VIOLATION_0), WorkspaceAccess.violations(legacyId, storedBeforeTheSync));
    // Only an id in row-id form shows that the save gave the stored entries rows.
    for (Object clientId : List.of(0, 7.5, -7, 3000000000L, "007")) {
      List<Object> stored = List.of(Map.of("workspaceId", clientId, "access", "old"));
      assertEquals(
          List.of(VIOLATION_0), WorkspaceAccess.violations(legacyId, stored), "id " + clientId);
    }
  }
}
