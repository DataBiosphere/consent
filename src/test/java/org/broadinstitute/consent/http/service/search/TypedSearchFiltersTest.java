package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class TypedSearchFiltersTest {

  private static final Function<String, SearchKey> DATASET_KEYS =
      key -> SearchFieldRegistry.require(SearchView.DATASETS, SearchOperation.FILTER, key);
  private static final Function<String, SearchKey> FUNDING_KEYS =
      key ->
          SearchFieldRegistry.requireAssetKey(
              SearchAssetType.FUNDING_RESOURCES, SearchOperation.FILTER, key);
  private static final TypedSearchLimits SMALL = new TypedSearchLimits(1_000, 5, 2, 2, 3, 4, 6);

  @Test
  void eachFilterGetsTheTypeOfItsKey() {
    List<SearchFilter> filters =
        parse(
            TypedSearchLimits.DEFAULT,
            "[{\"key\":\"dataType\",\"values\":[\"WGS\",\"WES\"]},"
                + "{\"key\":\"instantApproval\",\"values\":[true,false]},"
                + "{\"key\":\"participantCount\",\"gte\":100.5,\"lte\":200}]",
            DATASET_KEYS);

    assertEquals(
        List.of(
            new SearchFilter.Text(DatasetSearchKey.DATA_TYPE, List.of("WGS", "WES")),
            new SearchFilter.Flags(DatasetSearchKey.INSTANT_APPROVAL, List.of(true, false)),
            new SearchFilter.NumberRange(
                DatasetSearchKey.PARTICIPANT_COUNT, new BigDecimal("100.5"), new BigDecimal(200))),
        filters);
  }

  @Test
  void aRangeHasOneEndOrBoth() {
    assertEquals(
        List.of(
            new SearchFilter.DateRange(
                AssetFilterKey.FUNDING_DATE, null, LocalDate.of(2024, 2, 29)),
            new SearchFilter.DateRange(
                AssetFilterKey.FUNDING_DATE, LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 1))),
        parse(
            TypedSearchLimits.DEFAULT,
            "[{\"key\":\"fundingDate\",\"lte\":\"2024-02-29\"},"
                + "{\"key\":\"fundingDate\",\"gte\":\"2020-01-01\",\"lte\":\"2020-01-01\"}]",
            FUNDING_KEYS));
  }

  @Test
  void aRangeMayLeaveOutEitherEnd() {
    assertEquals(
        List.of(
            new SearchFilter.NumberRange(DatasetSearchKey.PARTICIPANT_COUNT, BigDecimal.ONE, null),
            new SearchFilter.NumberRange(DatasetSearchKey.PARTICIPANT_COUNT, null, BigDecimal.TEN),
            new SearchFilter.DateRange(
                AssetFilterKey.FUNDING_DATE, LocalDate.of(2020, 1, 1), null)),
        parse(
            TypedSearchLimits.DEFAULT,
            "[{\"key\":\"participantCount\",\"gte\":1},{\"key\":\"participantCount\",\"lte\":10},"
                + "{\"key\":\"fundingDate\",\"gte\":\"2020-01-01\"}]",
            key -> key.equals("fundingDate") ? FUNDING_KEYS.apply(key) : DATASET_KEYS.apply(key)));
  }

  @Test
  void anInvertedDateRangeIsRefused() {
    assertRefused(
        TypedSearchLimits.DEFAULT,
        "[{\"key\":\"fundingDate\",\"gte\":\"2021-01-02\",\"lte\":\"2021-01-01\"}]",
        FUNDING_KEYS,
        "Range gte is greater than lte: fundingDate");
  }

  @Test
  void aNumberThatIsNotDecimalIsRefused() {
    JsonArray filters = new JsonArray();
    JsonObject filter = new JsonObject();
    filter.addProperty("key", "participantCount");
    filter.add("gte", new JsonPrimitive(Double.NaN));
    filters.add(filter);
    TypedSearchFilters parser = new TypedSearchFilters(TypedSearchLimits.DEFAULT);

    TypedSearchException e =
        assertThrows(TypedSearchException.class, () -> parser.parse(filters, DATASET_KEYS));
    assertEquals("Range has an end of the wrong type: participantCount", e.getMessage());
  }

  @Test
  void onlyNumbersAndDatesAreRanges() {
    Stream.concat(Stream.of(DatasetSearchKey.values()), Stream.of(AssetFilterKey.values()))
        .filter(key -> key.filterMatch().isPresent())
        .forEach(
            key ->
                assertEquals(
                    key.type() == SearchValueType.NUMBER || key.type() == SearchValueType.DATE,
                    key.filterMatch().get() == SearchFilterMatch.RANGE,
                    key.key()));
  }

  @Test
  void noFiltersIsAnEmptyList() {
    assertEquals(
        List.of(), new TypedSearchFilters(TypedSearchLimits.DEFAULT).parse(null, DATASET_KEYS));
  }

  static Stream<Arguments> badFilters() {
    return Stream.of(
        arguments("{}", "Field filters must be a list"),
        arguments("[5]", "Each filter must be an object"),
        arguments("[{\"values\":[\"x\"]}]", "Missing filter key"),
        arguments("[{\"key\":5}]", "The filter key must be text"),
        arguments("[{\"key\":\"dataTyp\",\"values\":[\"x\"]}]", "Unknown filter key: dataTyp"),
        arguments(
            "[{\"key\":\"dataType\",\"values\":[]}]", "Filter needs one or more values: dataType"),
        arguments("[{\"key\":\"dataType\"}]", "Filter needs one or more values: dataType"),
        arguments(
            "[{\"key\":\"dataType\",\"values\":\"WGS\"}]",
            "Filter needs one or more values: dataType"),
        arguments(
            "[{\"key\":\"dac\",\"values\":[5]}]", "Filter has a value of the wrong type: dac"),
        arguments(
            "[{\"key\":\"dac\",\"values\":[null]}]", "Filter has a value of the wrong type: dac"),
        arguments("[{\"key\":\"dac\",\"values\":[\"x\"],\"gte\":1}]", "Filter needs values: dac"),
        arguments(
            "[{\"key\":\"dac\",\"values\":[\"x\"],\"other\":1}]",
            "Unknown field in filter dac: other"),
        arguments(
            "[{\"key\":\"instantApproval\",\"values\":[\"true\"]}]",
            "Filter has a value of the wrong type: instantApproval"),
        arguments("[{\"key\":\"participantCount\"}]", "Filter needs a range: participantCount"),
        arguments(
            "[{\"key\":\"participantCount\",\"values\":[\"1\"]}]",
            "Filter needs a range: participantCount"),
        arguments(
            "[{\"key\":\"participantCount\",\"gte\":1,\"other\":1}]",
            "Unknown field in filter participantCount: other"),
        arguments(
            "[{\"key\":\"participantCount\",\"gte\":\"a\"}]",
            "Range has an end of the wrong type: participantCount"),
        arguments(
            "[{\"key\":\"participantCount\",\"gte\":9,\"lte\":1}]",
            "Range gte is greater than lte: participantCount"),
        arguments("[{\"key\":\"dac\",\"lte\":1}]", "Filter needs values: dac"),
        arguments(
            "[{\"key\":\"participantCount\",\"gte\":[1]}]",
            "Range has an end of the wrong type: participantCount"));
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("badFilters")
  void aFilterThatBreaksTheContractIsABadRequest(String filters, String message) {
    assertRefused(TypedSearchLimits.DEFAULT, filters, DATASET_KEYS, message);
  }

  static Stream<Arguments> badDates() {
    return Stream.of(
        arguments("[{\"key\":\"fundingDate\",\"gte\":\"2021-02-30\"}]"),
        arguments("[{\"key\":\"fundingDate\",\"gte\":\"2021-1-01\"}]"),
        arguments("[{\"key\":\"fundingDate\",\"gte\":\"+12021-01-01\"}]"),
        arguments("[{\"key\":\"fundingDate\",\"lte\":20210101}]"));
  }

  @ParameterizedTest
  @MethodSource("badDates")
  void aDateEndMustBeAnIsoDate(String filters) {
    assertRefused(
        TypedSearchLimits.DEFAULT,
        filters,
        FUNDING_KEYS,
        "Range has an end of the wrong type: fundingDate");
  }

  @Test
  void aDateEndInYearZeroIsRefused() {
    assertRefused(
        TypedSearchLimits.DEFAULT,
        "[{\"key\":\"fundingDate\",\"gte\":\"0000-01-01\"}]",
        FUNDING_KEYS,
        "Range end is out of range: fundingDate");
  }

  @ParameterizedTest
  @ValueSource(strings = {"", " ", "\\t"})
  void aBlankFilterValueIsRefused(String blank) {
    assertRefused(
        TypedSearchLimits.DEFAULT,
        "[{\"key\":\"dac\",\"values\":[\"%s\"]}]".formatted(blank),
        DATASET_KEYS,
        "Filter value is blank: dac");
  }

  @Test
  void aFilterValueWithANulIsRefused() {
    assertRefused(
        TypedSearchLimits.DEFAULT,
        "[{\"key\":\"dac\",\"values\":[\"a\\u0000b\"]}]",
        DATASET_KEYS,
        "Filter value has a NUL character: dac");
  }

  static Stream<Arguments> limits() {
    return Stream.of(
        arguments(
            "[{\"key\":\"dac\",\"values\":[\"abcde\"]}]",
            "Filter value is longer than 4 characters: dac"),
        arguments(
            "[{\"key\":\"dac\",\"values\":[\"a\",\"b\"]},{\"key\":\"dataType\",\"values\":[\"c\",\"d\"]}]",
            "Filters have more than 3 values"),
        arguments(
            "[{\"key\":\"dac\",\"values\":[\"a\"]},{\"key\":\"dac\",\"values\":[\"b\"]},"
                + "{\"key\":\"dac\",\"values\":[\"c\"]}]",
            "Field filters has more than 2 entries"),
        arguments(
            "[{\"key\":\"participantCount\",\"gte\":12345}]",
            "Range has an end of the wrong type: participantCount"));
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("limits")
  void eachLimitIsAppliedToTheFilters(String filters, String message) {
    assertRefused(SMALL, filters, DATASET_KEYS, message);
  }

  @ParameterizedTest
  @ValueSource(strings = {"1e999999999", "1e-999999999", "-1e1001", "1e2147483647"})
  void aRangeEndThatPostgresNumericCannotHoldIsRefused(String end) {
    assertRefused(
        TypedSearchLimits.DEFAULT,
        "[{\"key\":\"participantCount\",\"gte\":%s}]".formatted(end),
        DATASET_KEYS,
        "Range end is out of range: participantCount");
  }

  @Test
  void aValueAtTheLengthLimitIsAccepted() {
    assertEquals(
        List.of(new SearchFilter.Text(DatasetSearchKey.DAC, List.of("abcd"))),
        parse(SMALL, "[{\"key\":\"dac\",\"values\":[\"abcd\"]}]", DATASET_KEYS));
  }

  private static List<SearchFilter> parse(
      TypedSearchLimits limits, String filters, Function<String, SearchKey> keys) {
    return new TypedSearchFilters(limits).parse(JsonParser.parseString(filters), keys);
  }

  private static void assertRefused(
      TypedSearchLimits limits, String filters, Function<String, SearchKey> keys, String message) {
    TypedSearchException e =
        assertThrows(TypedSearchException.class, () -> parse(limits, filters, keys));
    assertEquals(400, e.status());
    assertEquals(message, e.getMessage());
  }
}
