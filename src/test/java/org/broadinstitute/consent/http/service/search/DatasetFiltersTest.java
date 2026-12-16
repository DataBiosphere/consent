package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class DatasetFiltersTest {

  @Test
  void testNoFilterHasNoKey() {
    assertTrue(DatasetFilters.NONE.keys().isEmpty());
    assertNull(DatasetFilters.NONE.accessManagement());
    assertEquals(List.of(), DatasetFilters.NONE.dataType());
  }

  @Test
  void testEachFilterKeyOfTheRegistryCanBeBuilt() {
    DatasetFilters.Builder builder = DatasetFilters.builder();
    for (DatasetSearchKey key : DatasetSearchKey.values()) {
      key.filterMatch()
          .ifPresent(
              match -> {
                if (match == SearchFilterMatch.RANGE) {
                  builder.range(key, BigDecimal.ONE, null);
                } else if (key.type() == SearchValueType.BOOLEAN) {
                  builder.values(key, List.of(true));
                } else {
                  builder.values(key, List.of("x"));
                }
              });
    }

    Set<DatasetSearchKey> filterKeys = EnumSet.noneOf(DatasetSearchKey.class);
    Arrays.stream(DatasetSearchKey.values())
        .filter(key -> key.filterMatch().isPresent())
        .forEach(filterKeys::add);
    assertEquals(filterKeys, builder.build().keys());
  }

  @Test
  void testCaseIsKeptOnlyWhereTheKeyMatchesWithRegardToCase() {
    DatasetFilters filters =
        DatasetFilters.builder()
            .values(DatasetSearchKey.ACCESS_MANAGEMENT, List.of("Controlled"))
            .values(DatasetSearchKey.SO_APPROVAL_MODEL, List.of("PER_REQUEST"))
            .values(DatasetSearchKey.DATA_USE, List.of("GRU", "Hmb"))
            .values(DatasetSearchKey.DATA_USE_MODIFIERS, List.of("NPU"))
            .values(DatasetSearchKey.DATA_TYPE, List.of("WGS"))
            .values(DatasetSearchKey.DAC, List.of("Broad DAC"))
            .build();

    assertEquals(Set.of("Controlled"), filters.accessManagement());
    assertEquals(Set.of("PER_REQUEST"), filters.soApprovalModel());
    assertEquals(List.of(Set.of("gru", "hmb")), filters.dataUse());
    assertEquals(List.of(Set.of("npu")), filters.dataUseModifiers());
    assertEquals(List.of(Set.of("wgs")), filters.dataType());
    assertEquals(List.of(Set.of("Broad DAC")), filters.dac());
  }

  @Test
  void testTwoFiltersOnAKeyWithOneValueKeepTheCommonValues() {
    DatasetFilters filters =
        DatasetFilters.builder()
            .values(DatasetSearchKey.ACCESS_MANAGEMENT, List.of("open", "controlled"))
            .values(DatasetSearchKey.ACCESS_MANAGEMENT, List.of("controlled", "external"))
            .values(DatasetSearchKey.INSTANT_APPROVAL, List.of(true))
            .values(DatasetSearchKey.INSTANT_APPROVAL, List.of(false))
            .build();

    assertEquals(Set.of("controlled"), filters.accessManagement());
    assertEquals(Set.of(), filters.instantApproval());
  }

  @Test
  void testTwoDacFiltersAreKeptApartForSqlToFoldTheirCase() {
    // Java takes Σ and ς as one letter without regard to case; PostgreSQL's lower() keeps them
    // apart.
    DatasetFilters filters =
        DatasetFilters.builder()
            .values(DatasetSearchKey.DAC, List.of("Σ DAC", "Other DAC"))
            .values(DatasetSearchKey.DAC, List.of("ς DAC"))
            .build();

    assertEquals(List.of(Set.of("Σ DAC", "Other DAC"), Set.of("ς DAC")), filters.dac());
  }

  @Test
  void testTwoFiltersOnAListKeyAreKeptApart() {
    DatasetFilters filters =
        DatasetFilters.builder()
            .values(DatasetSearchKey.DATA_TYPE, List.of("WGS"))
            .values(DatasetSearchKey.DATA_TYPE, List.of("RNA"))
            .build();

    assertEquals(List.of(Set.of("wgs"), Set.of("rna")), filters.dataType());
  }

  @Test
  void testTwoRangesKeepTheTighterBounds() {
    DatasetFilters filters =
        DatasetFilters.builder()
            .range(DatasetSearchKey.PARTICIPANT_COUNT, BigDecimal.valueOf(10), null)
            .range(DatasetSearchKey.PARTICIPANT_COUNT, BigDecimal.valueOf(5), BigDecimal.TEN.pow(3))
            .range(DatasetSearchKey.PARTICIPANT_COUNT, null, BigDecimal.valueOf(500))
            .build();

    assertEquals(
        new DatasetFilters.Range(BigDecimal.valueOf(10), BigDecimal.valueOf(500)),
        filters.participantCount());
  }

  @Test
  void testALaterRangeCanTightenEitherBound() {
    DatasetFilters filters =
        DatasetFilters.builder()
            .range(DatasetSearchKey.PARTICIPANT_COUNT, BigDecimal.ONE, BigDecimal.valueOf(100))
            .range(DatasetSearchKey.PARTICIPANT_COUNT, BigDecimal.valueOf(5), BigDecimal.TEN.pow(3))
            .build();

    assertEquals(
        new DatasetFilters.Range(BigDecimal.valueOf(5), BigDecimal.valueOf(100)),
        filters.participantCount());
  }

  @Test
  void testNullListsReadAsNoFilter() {
    DatasetFilters filters = new DatasetFilters(null, null, null, null, null, null, null, null);

    assertEquals(List.of(), filters.dataUse());
    assertEquals(List.of(), filters.dataUseModifiers());
    assertEquals(List.of(), filters.dataType());
  }

  @Test
  void testRangeWithEqualBoundsIsPermitted() {
    DatasetFilters filters =
        DatasetFilters.builder()
            .range(DatasetSearchKey.PARTICIPANT_COUNT, BigDecimal.TEN, BigDecimal.TEN)
            .build();

    assertEquals(
        new DatasetFilters.Range(BigDecimal.TEN, BigDecimal.TEN), filters.participantCount());
  }

  @Test
  void testEmptyValuesAreRefused() {
    DatasetFilters.Builder builder = DatasetFilters.builder();
    List<String> empty = List.of();

    DatasetFilterException e =
        assertThrows(
            DatasetFilterException.class, () -> builder.values(DatasetSearchKey.DATA_TYPE, empty));
    assertEquals("Empty filter values: dataType", e.getMessage());
    assertThrows(
        DatasetFilterException.class, () -> builder.values(DatasetSearchKey.DATA_TYPE, null));
  }

  @Test
  void testValuesOfTheWrongTypeAreRefused() {
    DatasetFilters.Builder builder = DatasetFilters.builder();
    List<Object> number = List.of(1);
    List<Object> text = List.of("true");
    List<Object> withNull = Arrays.asList("WGS", null);

    assertThrows(
        DatasetFilterException.class, () -> builder.values(DatasetSearchKey.DATA_TYPE, number));
    assertThrows(
        DatasetFilterException.class,
        () -> builder.values(DatasetSearchKey.INSTANT_APPROVAL, text));
    DatasetFilterException e =
        assertThrows(
            DatasetFilterException.class,
            () -> builder.values(DatasetSearchKey.DATA_TYPE, withNull));
    assertEquals("Wrong filter value type: dataType", e.getMessage());
  }

  @Test
  void testABoundPostgresCannotReadIsRefused() {
    DatasetFilters.Builder builder = DatasetFilters.builder();
    BigDecimal huge = new BigDecimal("1E+200000");

    DatasetFilterException e =
        assertThrows(
            DatasetFilterException.class,
            () -> builder.range(DatasetSearchKey.PARTICIPANT_COUNT, huge, null));
    assertEquals("Filter range bound not valid: participantCount", e.getMessage());
    BigDecimal wrapping = new BigDecimal("1E2147483647");
    assertThrows(
        DatasetFilterException.class,
        () -> builder.range(DatasetSearchKey.PARTICIPANT_COUNT, wrapping, null));
    BigDecimal fine = new BigDecimal("1E-1001");
    assertThrows(
        DatasetFilterException.class,
        () -> builder.range(DatasetSearchKey.PARTICIPANT_COUNT, fine, null));
    assertThrows(
        DatasetFilterException.class,
        () -> builder.range(DatasetSearchKey.PARTICIPANT_COUNT, null, huge));
  }

  @Test
  void testARepeatedListFilterIsKeptOnce() {
    DatasetFilters filters =
        DatasetFilters.builder()
            .values(DatasetSearchKey.DATA_TYPE, List.of("WGS", "RNA"))
            .values(DatasetSearchKey.DATA_TYPE, List.of("RNA", "WGS"))
            .values(DatasetSearchKey.DATA_TYPE, List.of("WGS"))
            .values(DatasetSearchKey.DAC, List.of("DAC A"))
            .values(DatasetSearchKey.DAC, List.of("DAC A"))
            .build();

    assertEquals(List.of(Set.of("wgs", "rna"), Set.of("wgs")), filters.dataType());
    assertEquals(List.of(Set.of("DAC A")), filters.dac());
  }

  @Test
  void testABoundOfAThousandDigitsOnEachSideIsPermitted() {
    BigDecimal largest = new BigDecimal("1E+999");
    BigDecimal smallest = new BigDecimal("1E-1000");

    DatasetFilters filters =
        DatasetFilters.builder()
            .range(DatasetSearchKey.PARTICIPANT_COUNT, smallest, largest)
            .build();

    assertEquals(new DatasetFilters.Range(smallest, largest), filters.participantCount());
    DatasetFilters.Builder builder = DatasetFilters.builder();
    BigDecimal tooLarge = new BigDecimal("1E+1000");
    assertThrows(
        DatasetFilterException.class,
        () -> builder.range(DatasetSearchKey.PARTICIPANT_COUNT, null, tooLarge));
  }

  @Test
  void testTheConstructorCopiesEachSet() {
    Set<String> dac = new HashSet<>(Set.of("dac a"));
    Set<String> access = new HashSet<>(Set.of("open"));
    List<Set<String>> dacFilters = new ArrayList<>(List.of(dac));

    DatasetFilters filters =
        new DatasetFilters(access, null, null, null, dacFilters, null, null, null);
    dac.add("dac b");
    access.add("controlled");
    dacFilters.add(Set.of("dac c"));

    assertEquals(List.of(Set.of("dac a")), filters.dac());
    assertEquals(Set.of("open"), filters.accessManagement());
  }

  @Test
  void testTextWithANulIsRefusedWithoutTheValue() {
    DatasetFilters.Builder builder = DatasetFilters.builder();
    List<Object> listValue = List.of("WG\u0000S");
    List<Object> oneValue = List.of("open\u0000");

    DatasetFilterException e =
        assertThrows(
            DatasetFilterException.class,
            () -> builder.values(DatasetSearchKey.DATA_TYPE, listValue));
    assertEquals("Invalid filter value: dataType", e.getMessage());
    assertThrows(
        DatasetFilterException.class,
        () -> builder.values(DatasetSearchKey.ACCESS_MANAGEMENT, oneValue));
  }

  @Test
  void testValuesOnARangeKeyAreRefused() {
    DatasetFilters.Builder builder = DatasetFilters.builder();
    List<Object> values = List.of(100);

    DatasetFilterException e =
        assertThrows(
            DatasetFilterException.class,
            () -> builder.values(DatasetSearchKey.PARTICIPANT_COUNT, values));
    assertEquals("Filter key takes a range: participantCount", e.getMessage());
  }

  @Test
  void testRangeOnATextKeyIsRefused() {
    DatasetFilters.Builder builder = DatasetFilters.builder();

    DatasetFilterException e =
        assertThrows(
            DatasetFilterException.class,
            () -> builder.range(DatasetSearchKey.DAC, BigDecimal.ONE, null));
    assertEquals("Filter key takes no range: dac", e.getMessage());
  }

  @Test
  void testRangeWithoutABoundIsRefused() {
    DatasetFilters.Builder builder = DatasetFilters.builder();

    assertThrows(
        DatasetFilterException.class,
        () -> builder.range(DatasetSearchKey.PARTICIPANT_COUNT, null, null));
  }

  @Test
  void testRangeWithGteGreaterThanLteIsRefused() {
    DatasetFilters.Builder builder = DatasetFilters.builder();
    BigDecimal two = BigDecimal.valueOf(2);

    DatasetFilterException e =
        assertThrows(
            DatasetFilterException.class,
            () -> builder.range(DatasetSearchKey.PARTICIPANT_COUNT, two, BigDecimal.ONE));
    assertEquals("Range gte is greater than lte: participantCount", e.getMessage());
  }

  @ParameterizedTest
  @EnumSource(
      value = DatasetSearchKey.class,
      names = {"DATASET_NAME", "DATASET_IDENTIFIER", "STUDY_NAME"})
  void testKeyWithoutAFilterIsRefused(DatasetSearchKey key) {
    DatasetFilters.Builder builder = DatasetFilters.builder();
    List<String> values = List.of("x");

    SearchFieldException e =
        assertThrows(SearchFieldException.class, () -> builder.values(key, values));
    assertEquals("Unknown filter key: " + key.key(), e.getMessage());
  }
}
