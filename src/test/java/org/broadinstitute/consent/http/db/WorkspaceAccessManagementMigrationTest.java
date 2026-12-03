package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.enumeration.PropertyType;
import org.broadinstitute.consent.http.models.StudyAssets;
import org.broadinstitute.consent.http.models.User;
import org.jdbi.v3.core.Handle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Exercises the data migration in changelog-consent-2026-12-01-workspace-access-management.xml,
 * which copies a workspace's deprecated free-text `access` into the `accessManagement` enum.
 *
 * <p>Liquibase runs the changeset against an empty schema at test startup, which only proves the
 * SQL parses. This test reads the SQL out of the shipped changeset and runs it over stored rows.
 */
class WorkspaceAccessManagementMigrationTest extends DAOTestHelper {

  private static final Path CHANGESET =
      Path.of(
          "src/main/resources/changesets/changelog-consent-2026-12-01-workspace-access-management.xml");

  private static Stream<Arguments> copiedAccessValues() {
    return Stream.of(
        Arguments.of(
            "an exact enum value",
            "[{\"name\": \"w\", \"access\": \"open\"}]",
            "[{\"name\": \"w\", \"access\": \"open\", \"accessManagement\": \"open\"}]"),
        Arguments.of(
            "mixed case and spaces",
            "[{\"access\": \" Controlled \"}]",
            "[{\"access\": \" Controlled \", \"accessManagement\": \"controlled\"}]"),
        Arguments.of(
            "a JSON null accessManagement",
            "[{\"access\": \"external\", \"accessManagement\": null}]",
            "[{\"access\": \"external\", \"accessManagement\": \"external\"}]"),
        Arguments.of(
            "open with a JSON null dataUse",
            "[{\"access\": \"open\", \"dataUse\": null}]",
            "[{\"access\": \"open\", \"dataUse\": null, \"accessManagement\": \"open\"}]"),
        // An escaped backslash followed by u0000 is plain text, not a NUL escape.
        Arguments.of(
            "a literal backslash before u0000",
            "[{\"name\": \"a\\\\u0000b\", \"access\": \"open\"}]",
            "[{\"name\": \"a\\\\u0000b\", \"access\": \"open\", \"accessManagement\": \"open\"}]"));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("copiedAccessValues")
  void testCopiesAccessIntoAccessManagement(String label, String stored, String expected)
      throws Exception {
    Integer studyId = insertStudyWithWorkspaces(stored);

    runMigration();

    assertWorkspaces(studyId, expected);
  }

  @Test
  void testKeepsAnExistingAccessManagement() throws Exception {
    String workspaces = "[{\"access\": \"open\", \"accessManagement\": \"controlled\"}]";
    Integer studyId = insertStudyWithWorkspaces(workspaces);

    runMigration();

    assertWorkspaces(studyId, workspaces);
  }

  @Test
  void testLeavesOtherAccessValuesAlone() throws Exception {
    String workspaces =
        """
        [{"access": "public"}, {"access": 7}, {"name": "no access"}, "x", {"access": ""}]
        """;
    Integer studyId = insertStudyWithWorkspaces(workspaces);

    runMigration();

    assertWorkspaces(studyId, workspaces);
  }

  @Test
  void testKeepsEntryOrderAndOtherKeys() throws Exception {
    Integer studyId =
        insertStudyWithWorkspaces(
            """
            [{"workspaceId": 1, "access": "public"},
             {"workspaceId": 2, "access": "CONTROLLED", "tools": ["a"],
              "dataUse": {"generalUse": true}},
             {"workspaceId": 3}]
            """);

    runMigration();

    assertWorkspaces(
        studyId,
        """
        [{"workspaceId": 1, "access": "public"},
         {"workspaceId": 2, "access": "CONTROLLED", "tools": ["a"],
          "dataUse": {"generalUse": true}, "accessManagement": "controlled"},
         {"workspaceId": 3}]
        """);
  }

  /**
   * A missing access management requires exactly one primary data use, and open requires none
   * (DataUsePrimaryValidator). Copying open onto an entry with a data use could store a pair the
   * write rules reject, so that entry is left for a person to review.
   */
  @Test
  void testLeavesOpenWithDataUseAlone() throws Exception {
    String workspaces = "[{\"access\": \"open\", \"dataUse\": {\"generalUse\": true}}]";
    Integer studyId = insertStudyWithWorkspaces(workspaces);

    runMigration();

    assertWorkspaces(studyId, workspaces);
  }

  /**
   * Gson writes a NUL character as the escape \u0000, which the text column accepts but jsonb
   * rejects. Such a row must be skipped, not fail the migration for every other study.
   */
  @Test
  void testSkipsRowsWithAnEscapedNul() throws Exception {
    String withNul = "[{\"name\": \"a\\u0000b\", \"access\": \"controlled\"}]";
    Integer nulStudyId = insertStudyWithWorkspaces(withNul);
    Integer studyId = insertStudyWithWorkspaces("[{\"access\": \"open\"}]");

    runMigration();

    assertEquals(withNul, property(nulStudyId, StudyAssets.WORKSPACES));
    assertWorkspaces(studyId, "[{\"access\": \"open\", \"accessManagement\": \"open\"}]");
  }

  /**
   * A String-typed study property is bare text, not JSON, so a cast on it would fail the whole
   * migration. A `workspaces` value that is not an array would fail the array functions.
   */
  @Test
  void testSkipsNonArrayRowsAndNonJsonProperties() throws Exception {
    Integer bystanderId = insertStudy();
    studyDAO.insertStudyProperty(
        bystanderId, "phenotypeIndication", PropertyType.String.toString(), "Cancer");
    Integer objectStudyId = insertStudyWithWorkspaces("{\"access\": \"open\"}");
    Integer emptyStudyId = insertStudyWithWorkspaces("[]");
    Integer studyId = insertStudyWithWorkspaces("[{\"access\": \"open\"}]");

    runMigration();

    assertEquals("Cancer", property(bystanderId, "phenotypeIndication"));
    assertWorkspaces(objectStudyId, "{\"access\": \"open\"}");
    assertWorkspaces(emptyStudyId, "[]");
    assertWorkspaces(studyId, "[{\"access\": \"open\", \"accessManagement\": \"open\"}]");
  }

  /**
   * study_property.value is text, so a `workspaces` row can hold something that is not JSON at all.
   * A cast on it would fail the whole migration, so such a row must be skipped.
   */
  @Test
  void testSkipsMalformedWorkspacesValues() throws Exception {
    Integer emptyStudyId = insertStudyWithWorkspaces("");
    Integer brokenStudyId = insertStudyWithWorkspaces("[{\"access\": \"open\"");
    Integer studyId = insertStudyWithWorkspaces("[{\"access\": \"open\"}]");

    runMigration();

    assertEquals("", property(emptyStudyId, StudyAssets.WORKSPACES));
    assertEquals("[{\"access\": \"open\"", property(brokenStudyId, StudyAssets.WORKSPACES));
    assertWorkspaces(studyId, "[{\"access\": \"open\", \"accessManagement\": \"open\"}]");
  }

  /**
   * JSON syntax allows values that jsonb cannot hold, such as a number out of range or a lone
   * surrogate escape. A cast on one would fail the whole migration, so such a row must be skipped.
   */
  @Test
  void testSkipsValuesThatJsonbRejects() throws Exception {
    String hugeNumber = "[{\"access\": \"open\", \"n\": 1e1000000}]";
    String loneSurrogate = "[{\"name\": \"\\ud800\", \"access\": \"open\"}]";
    Integer numberStudyId = insertStudyWithWorkspaces(hugeNumber);
    Integer surrogateStudyId = insertStudyWithWorkspaces(loneSurrogate);
    Integer studyId = insertStudyWithWorkspaces("[{\"access\": \"open\"}]");

    runMigration();

    assertEquals(hugeNumber, property(numberStudyId, StudyAssets.WORKSPACES));
    assertEquals(loneSurrogate, property(surrogateStudyId, StudyAssets.WORKSPACES));
    assertWorkspaces(studyId, "[{\"access\": \"open\", \"accessManagement\": \"open\"}]");
  }

  /**
   * The app updates a workspaces row in place. An edit that commits while the migration runs must
   * not be overwritten by a value the migration computed from the older row.
   */
  @Test
  void testKeepsAConcurrentEdit() throws Exception {
    Integer studyId = insertStudyWithWorkspaces("[{\"name\": \"old\", \"access\": \"open\"}]");
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try (Handle editor = jdbi.open()) {
      editor.begin();
      editor
          .createUpdate(
              "UPDATE study_property SET value = :value WHERE study_id = :studyId AND key = :key")
          .bind("value", "[{\"name\": \"edited\", \"access\": \"controlled\"}]")
          .bind("studyId", studyId)
          .bind("key", StudyAssets.WORKSPACES)
          .execute();
      Future<Void> migration =
          executor.submit(
              () -> {
                runMigration();
                return null;
              });
      awaitALockWaiter();
      editor.commit();
      migration.get(30, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }

    assertWorkspaces(
        studyId,
        "[{\"name\": \"edited\", \"access\": \"controlled\","
            + " \"accessManagement\": \"controlled\"}]");
  }

  /** Returns when another session waits for a lock, so the migration is known to be blocked. */
  private void awaitALockWaiter() {
    jdbi.useHandle(
        handle ->
            handle.execute(
                """
                DO $$
                BEGIN
                  FOR i IN 1..400 LOOP
                    IF EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted) THEN
                      RETURN;
                    END IF;
                    PERFORM pg_sleep(0.05);
                  END LOOP;
                  RAISE EXCEPTION 'the migration did not wait for the row lock';
                END $$
                """));
  }

  @Test
  void testIsIdempotent() throws Exception {
    Integer studyId = insertStudyWithWorkspaces("[{\"access\": \"open\"}]");

    runMigration();
    runMigration();

    assertWorkspaces(studyId, "[{\"access\": \"open\", \"accessManagement\": \"open\"}]");
  }

  /** Runs the single &lt;sql&gt; block from the shipped changeset. */
  private void runMigration() throws Exception {
    String changeset = Files.readString(CHANGESET);
    Matcher matcher = Pattern.compile("<sql>(.*?)</sql>", Pattern.DOTALL).matcher(changeset);
    List<String> blocks = matcher.results().map(result -> result.group(1)).toList();
    assertEquals(1, blocks.size(), "changeset should ship one <sql> block");
    jdbi.useHandle(handle -> handle.createScript(blocks.getFirst().trim()).execute());
  }

  private Integer insertStudy() {
    User user = createUser();
    return studyDAO.insertStudy(
        randomAlphabetic(20),
        randomAlphabetic(20),
        randomAlphabetic(20),
        null,
        List.of(randomAlphabetic(10)),
        true,
        user.getUserId(),
        UUID.randomUUID());
  }

  private Integer insertStudyWithWorkspaces(String workspaces) {
    Integer studyId = insertStudy();
    studyDAO.insertStudyProperty(
        studyId, StudyAssets.WORKSPACES, PropertyType.Json.toString(), workspaces);
    return studyId;
  }

  private void assertWorkspaces(Integer studyId, String expected) {
    assertEquals(
        JsonParser.parseString(expected),
        JsonParser.parseString(property(studyId, StudyAssets.WORKSPACES)));
  }

  private String property(Integer studyId, String key) {
    return jdbi.withHandle(
        handle ->
            handle
                .createQuery(
                    "SELECT value FROM study_property WHERE study_id = :studyId AND key = :key")
                .bind("studyId", studyId)
                .bind("key", key)
                .mapTo(String.class)
                .one());
  }
}
