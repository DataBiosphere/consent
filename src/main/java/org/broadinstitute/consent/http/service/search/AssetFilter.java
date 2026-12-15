package org.broadinstitute.consent.http.service.search;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

/**
 * One filter of a request on an asset key (typed search contract, section 4): a list of values for
 * a text key, or a range with one or both bounds for a number or date key.
 *
 * @param values The values of a text key, any of which matches; null for a range key
 * @param gte The lower bound of a range, or null
 * @param lte The upper bound of a range, or null
 */
public record AssetFilter(AssetFilterKey key, List<String> values, String gte, String lte) {

  private static final Pattern DATE = Pattern.compile("\\d{4}-\\d{2}-\\d{2}");
  // PostgreSQL refuses year 0 and larger exponents, so such a bound must be a 400, not a 500.
  private static final int MAX_NUMBER_DIGITS = 1000;
  // ASCII only: BigDecimal reads any Unicode digit, PostgreSQL's numeric does not.
  private static final Pattern NUMBER =
      Pattern.compile("[+-]?(\\d+\\.?\\d*|\\.\\d+)([eE][+-]?\\d+)?");

  public AssetFilter {
    if (key == null) {
      throw new IllegalArgumentException("An asset filter needs a key");
    }
    if (key.filterMatch().orElseThrow() == SearchFilterMatch.RANGE) {
      if (values != null || (gte == null && lte == null)) {
        throw new IllegalArgumentException("A range needs a bound and no values: " + key.key());
      }
      gte = checkBound(key, gte);
      lte = checkBound(key, lte);
      checkOrder(key, gte, lte);
    } else {
      if (gte != null || lte != null) {
        throw new IllegalArgumentException("A filter needs values and no range: " + key.key());
      }
      values = checkValues(key, values);
    }
  }

  public static AssetFilter values(AssetFilterKey key, String... values) {
    // Not List.of, which throws on a null before the constructor can refuse it with its message.
    return new AssetFilter(key, values == null ? null : Arrays.asList(values), null, null);
  }

  public static AssetFilter range(AssetFilterKey key, String gte, String lte) {
    return new AssetFilter(key, null, gte, lte);
  }

  private static List<String> checkValues(AssetFilterKey key, List<String> values) {
    if (values == null || values.isEmpty()) {
      throw new IllegalArgumentException("A filter needs values and no range: " + key.key());
    }
    if (values.stream().anyMatch(value -> value == null || value.isBlank())) {
      throw new IllegalArgumentException("A filter value is blank: " + key.key());
    }
    // PostgreSQL cannot store a NUL in jsonb, so the query would fail.
    if (values.stream().anyMatch(value -> value.indexOf('\0') >= 0)) {
      throw new IllegalArgumentException("A filter value is not valid: " + key.key());
    }
    return List.copyOf(values);
  }

  private static void checkOrder(AssetFilterKey key, String gte, String lte) {
    if (gte != null && lte != null && compare(key, gte, lte) > 0) {
      throw new IllegalArgumentException("A range's gte is greater than its lte: " + key.key());
    }
  }

  /**
   * The bound as SQL reads it: a date as it is, a number in plain notation, since PostgreSQL
   * refuses an exponent past 1000 in a numeric literal.
   */
  private static String checkBound(AssetFilterKey key, String bound) {
    if (bound == null) {
      return null;
    }
    try {
      if (key.type() == SearchValueType.DATE) {
        if (!DATE.matcher(bound).matches() || LocalDate.parse(bound).getYear() < 1) {
          throw new IllegalArgumentException("Not a date bound of " + key.key());
        }
        return bound;
      }
      // Checked before parsing: BigDecimal reads a long digit string in super-linear time.
      if (bound.length() > MAX_NUMBER_DIGITS + 20 || !NUMBER.matcher(bound).matches()) {
        throw new IllegalArgumentException("Not a bound of " + key.key());
      }
      BigDecimal number = new BigDecimal(bound);
      if ((long) number.precision() - number.scale() > MAX_NUMBER_DIGITS
          || number.scale() > MAX_NUMBER_DIGITS) {
        throw new IllegalArgumentException("Not a bound of " + key.key());
      }
      return number.toPlainString();
    } catch (DateTimeParseException | NumberFormatException e) {
      throw new IllegalArgumentException("Not a bound of " + key.key(), e);
    }
  }

  private static int compare(AssetFilterKey key, String gte, String lte) {
    return key.type() == SearchValueType.DATE
        ? LocalDate.parse(gte).compareTo(LocalDate.parse(lte))
        : new BigDecimal(gte).compareTo(new BigDecimal(lte));
  }
}
