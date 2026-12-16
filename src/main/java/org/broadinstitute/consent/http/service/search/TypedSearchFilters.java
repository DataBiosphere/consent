package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.TypedSearchException.badRequest;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Reads the {@code filters} of a typed search request (typed search contract, sections 4 and 6). A
 * key that matches a range takes {@code gte}, {@code lte}, or both; each other key takes a list of
 * one or more values of its type. A message names the key, never a value.
 */
final class TypedSearchFilters {

  // The name of a JSON member, not a cryptographic key.
  // nosemgrep: gitlab.find_sec_bugs.HARD_CODE_KEY-2
  private static final String KEY = "key";
  private static final String VALUES = "values";
  private static final String GTE = "gte";
  private static final String LTE = "lte";

  /** The digits that PostgreSQL {@code numeric} holds on each side of the decimal point. */
  private static final int MAX_NUMERIC_DIGITS = 1_000;

  private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");

  private final TypedSearchLimits limits;
  private int valueCount;

  TypedSearchFilters(TypedSearchLimits limits) {
    this.limits = limits;
  }

  /**
   * @param keys The filter keys of the request: a function that throws {@link SearchFieldException}
   *     for a key that the view or the asset type does not permit
   */
  List<SearchFilter> parse(JsonElement value, Function<String, SearchKey> keys) {
    if (value == null) {
      return List.of();
    }
    if (!value.isJsonArray()) {
      throw badRequest("Field filters must be a list");
    }
    JsonArray elements = value.getAsJsonArray();
    if (elements.size() > limits.maxFilters()) {
      throw badRequest("Field filters has more than %d entries".formatted(limits.maxFilters()));
    }
    List<SearchFilter> filters = new ArrayList<>();
    for (JsonElement element : elements) {
      JsonObject filter = TypedSearchJson.object(element, "Each filter must be an object");
      String name = TypedSearchJson.requiredKey(filter, "filter");
      SearchKey key = TypedSearchJson.wrapped(() -> keys.apply(name));
      boolean range = key.filterMatch().orElseThrow() == SearchFilterMatch.RANGE;
      filters.add(range ? range(filter, key) : values(filter, key));
    }
    return filters;
  }

  private SearchFilter values(JsonObject filter, SearchKey key) {
    if (filter.has(GTE) || filter.has(LTE)) {
      throw badRequest("Filter needs values: " + key.key());
    }
    TypedSearchJson.onlyFields(filter, Set.of(KEY, VALUES), "filter " + key.key());
    JsonElement values = filter.get(VALUES);
    if (values == null || !values.isJsonArray() || values.getAsJsonArray().isEmpty()) {
      throw badRequest("Filter needs one or more values: " + key.key());
    }
    valueCount += values.getAsJsonArray().size();
    if (valueCount > limits.maxFilterValues()) {
      throw badRequest("Filters have more than %d values".formatted(limits.maxFilterValues()));
    }
    if (key.type() == SearchValueType.BOOLEAN) {
      List<Boolean> flags = new ArrayList<>();
      for (JsonElement value : values.getAsJsonArray()) {
        if (!TypedSearchJson.isBoolean(value)) {
          throw wrongType(key);
        }
        flags.add(value.getAsBoolean());
      }
      return new SearchFilter.Flags(key, flags);
    }
    List<String> texts = new ArrayList<>();
    for (JsonElement value : values.getAsJsonArray()) {
      if (!TypedSearchJson.isString(value)) {
        throw wrongType(key);
      }
      String text = value.getAsString();
      if (text.codePointCount(0, text.length()) > limits.maxTextLength()) {
        throw badRequest(
            "Filter value is longer than %d characters: %s"
                .formatted(limits.maxTextLength(), key.key()));
      }
      if (text.isBlank()) {
        throw badRequest("Filter value is blank: " + key.key());
      }
      if (TypedSearchJson.hasNul(text)) {
        throw badRequest("Filter value has a NUL character: " + key.key());
      }
      texts.add(text);
    }
    return new SearchFilter.Text(key, texts);
  }

  private SearchFilter range(JsonObject filter, SearchKey key) {
    if (filter.has(VALUES) || !(filter.has(GTE) || filter.has(LTE))) {
      throw badRequest("Filter needs a range: " + key.key());
    }
    TypedSearchJson.onlyFields(filter, Set.of(KEY, GTE, LTE), "filter " + key.key());
    JsonElement gte = filter.get(GTE);
    JsonElement lte = filter.get(LTE);
    if (key.type() == SearchValueType.DATE) {
      LocalDate from = gte == null ? null : date(gte, key);
      LocalDate to = lte == null ? null : date(lte, key);
      if (from != null && to != null && from.isAfter(to)) {
        throw inverted(key);
      }
      return new SearchFilter.DateRange(key, from, to);
    }
    BigDecimal from = gte == null ? null : number(gte, key);
    BigDecimal to = lte == null ? null : number(lte, key);
    if (from != null && to != null && from.compareTo(to) > 0) {
      throw inverted(key);
    }
    return new SearchFilter.NumberRange(key, from, to);
  }

  private static LocalDate date(JsonElement end, SearchKey key) {
    if (!TypedSearchJson.isString(end) || !DATE.matcher(end.getAsString()).matches()) {
      throw wrongRangeType(key);
    }
    LocalDate date;
    try {
      date = LocalDate.parse(end.getAsString());
    } catch (DateTimeParseException e) {
      throw wrongRangeType(key);
    }
    // PostgreSQL has no year 0.
    if (date.getYear() < 1) {
      throw badRequest("Range end is out of range: " + key.key());
    }
    return date;
  }

  private BigDecimal number(JsonElement end, SearchKey key) {
    if (!(end instanceof JsonPrimitive primitive)
        || !primitive.isNumber()
        || primitive.getAsString().length() > limits.maxTextLength()) {
      throw wrongRangeType(key);
    }
    BigDecimal number;
    try {
      number = new BigDecimal(primitive.getAsString());
    } catch (NumberFormatException e) {
      throw wrongRangeType(key);
    }
    if (number.scale() > MAX_NUMERIC_DIGITS
        || (long) number.precision() - number.scale() > MAX_NUMERIC_DIGITS) {
      throw badRequest("Range end is out of range: " + key.key());
    }
    return number;
  }

  private static TypedSearchException wrongType(SearchKey key) {
    return badRequest("Filter has a value of the wrong type: " + key.key());
  }

  private static TypedSearchException wrongRangeType(SearchKey key) {
    return badRequest("Range has an end of the wrong type: " + key.key());
  }

  private static TypedSearchException inverted(SearchKey key) {
    return badRequest("Range gte is greater than lte: " + key.key());
  }
}
