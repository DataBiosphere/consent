package org.broadinstitute.consent.http.db;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeout;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.time.Duration;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DatasetPhraseCombiningMarksTest extends MigrationTestHelper {

  private static final String PHRASE_CHANGELOG =
      "changesets/changelog-consent-2026-12-15-dataset-phrase-prefix.xml";

  @Override
  protected String changelog() {
    return "changesets/changelog-consent-2026-12-17-dataset-phrase-combining-marks.xml";
  }

  @Override
  protected void createPreMigrationSchema() throws Exception {
    update(PHRASE_CHANGELOG);
  }

  @BeforeEach
  void setUp() throws Exception {
    update();
  }

  @Test
  void indexesAValueWithAVeryLongRunOfMarksQuickly() throws SQLException {
    // 163 seconds before the limit. A statement timeout does not stop normalize().
    String acute = "\u0301";
    String value = "renal" + acute.repeat(100_000) + "\u0327".repeat(99_000) + " carcinoma";
    String sameText = "renal" + acute.repeat(30) + " carcinoma";
    String sql = "SELECT CAST(dataset_phrase_search_vector(?) AS text)";
    assertTimeout(Duration.ofSeconds(5), () -> assertEquals(call(sql, sameText), call(sql, value)));
  }

  @Test
  void limitsARunOfEachCharacterThatNormalizationSorts() throws SQLException {
    List<String> marks =
        IntStream.rangeClosed(1, Character.MAX_CODE_POINT)
            .filter(codePoint -> codePoint < 0xD800 || codePoint > 0xDFFF)
            .mapToObj(Character::toString)
            .filter(DatasetPhraseCombiningMarksTest::isSorted)
            .toList();
    assertEquals(runs(marks, 30), call("SELECT dataset_phrase_limit_marks(?)", runs(marks, 31)));
  }

  @Test
  void keepsTheWordBoundaryOfALongRun() throws SQLException {
    // U+0334 is not part of a word.
    assertEquals(
        "foo bar",
        call("SELECT dataset_phrase_search_text(?)", "foo" + "\u0334".repeat(40) + "bar"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"Jóse García", "ȩ́", "ที่นี่", "東京 한글", "שָׁלוֹם", "क्ष़"})
  void leavesRealTextAsItIs(String value) throws SQLException {
    assertEquals(value, call("SELECT dataset_phrase_limit_marks(?)", value));
  }

  @Test
  void keepsARunOfThirtyMarks() throws SQLException {
    String value = "a" + "́".repeat(30) + "b";
    assertEquals(value, call("SELECT dataset_phrase_limit_marks(?)", value));
  }

  @Test
  void rollsBackToTheEarlierFunction() throws Exception {
    rollback();
    assertNull(queryObject("SELECT to_regprocedure('dataset_phrase_limit_marks(text)')"));
    assertEquals("José a", call("SELECT dataset_phrase_search_text(?)", "José, a"));
  }

  private static String runs(List<String> marks, int length) {
    return marks.stream().map(mark -> "a" + mark.repeat(length)).collect(Collectors.joining());
  }

  /**
   * Whether normalization sorts the character: it moves the first mark of its decomposition past
   * one of two marks, one with the lowest combining class and one with a high class.
   */
  private static boolean isSorted(String character) {
    String first = Character.toString(decompose(character).codePointAt(0));
    return isReordered(first + "\u0334") || isReordered("\u0301" + first);
  }

  private static boolean isReordered(String text) {
    return !decompose(text).equals(text);
  }

  private static String decompose(String text) {
    return Normalizer.normalize(text, Normalizer.Form.NFD);
  }

  private static String call(String sql, String value) throws SQLException {
    try (Connection connection = connection();
        PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, value);
      try (ResultSet result = statement.executeQuery()) {
        result.next();
        return result.getString(1);
      }
    }
  }
}
