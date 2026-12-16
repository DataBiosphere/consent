package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;

class AssetFilterTest {

  @Test
  void testAFilterNeedsAKey() {
    IllegalArgumentException e =
        assertThrows(IllegalArgumentException.class, () -> AssetFilter.values(null, "MIT"));
    assertEquals("An asset filter needs a key", e.getMessage());
  }

  @Test
  void testAValueFilterRefusesABound() {
    List<String> values = List.of("MIT");

    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () -> new AssetFilter(AssetFilterKey.MODEL_LICENSE, values, null, "2"));
    assertEquals("A filter needs values and no range: modelLicense", e.getMessage());
    assertThrows(
        IllegalArgumentException.class,
        () -> new AssetFilter(AssetFilterKey.MODEL_LICENSE, values, "1", null));
  }

  @Test
  void testAnInvertedRangeIsRefused() {
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () -> AssetFilter.range(AssetFilterKey.TRIAL_DATES, "2025-12-31", "2019-01-01"));
    assertEquals("A range's gte is greater than its lte: clinicalTrialDates", e.getMessage());
    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "12.5", "2"));
    assertDoesNotThrow(
        () -> AssetFilter.range(AssetFilterKey.TRIAL_DATES, "2020-01-01", "2020-01-01"));
  }

  @Test
  void testABadBoundIsRefusedWithoutRepeatingIt() {
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () -> AssetFilter.range(AssetFilterKey.TRIAL_DATES, "secret-value", null));
    assertEquals("Not a date bound of clinicalTrialDates", e.getMessage());
    IllegalArgumentException number =
        assertThrows(
            IllegalArgumentException.class,
            () -> AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "secret", null));
    assertEquals("Not a bound of biospecimenPostMortemInterval", number.getMessage());
  }

  @Test
  void testBoundsPostgresCannotReadAreRefused() {
    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.range(AssetFilterKey.TRIAL_DATES, "0000-01-01", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "1e200000", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "\u0661\u0662", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "\uff11\uff12", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "0.1e1002", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "1e-1001", null));
    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "1e2147483647", null));
    String longNumber = "1".repeat(1_000_000);
    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, longNumber, null));
    assertEquals(
        "-150", AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "-1.5e2", ".5").gte());
    assertEquals(
        "1" + "0".repeat(999),
        AssetFilter.range(AssetFilterKey.BIOSPECIMEN_INTERVAL, "0.0001e1003", null).gte());
  }

  @Test
  void testAValueWithANulIsRefusedWithoutRepeatingIt() {
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () -> AssetFilter.values(AssetFilterKey.MODEL_LICENSE, "MIT\u0000"));
    assertEquals("A filter value is not valid: modelLicense", e.getMessage());
  }

  @Test
  void testBlankAndNullValuesAreRefused() {
    List<String> withNull = Arrays.asList("MIT", null);

    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.values(AssetFilterKey.MODEL_LICENSE, " "));
    IllegalArgumentException e =
        assertThrows(
            IllegalArgumentException.class,
            () -> new AssetFilter(AssetFilterKey.MODEL_LICENSE, withNull, null, null));
    assertEquals("A filter value is blank: modelLicense", e.getMessage());
    IllegalArgumentException fromFactory =
        assertThrows(
            IllegalArgumentException.class,
            () -> AssetFilter.values(AssetFilterKey.MODEL_LICENSE, "MIT", null));
    assertEquals("A filter value is blank: modelLicense", fromFactory.getMessage());
    assertThrows(
        IllegalArgumentException.class,
        () -> AssetFilter.values(AssetFilterKey.MODEL_LICENSE, (String[]) null));
  }
}
