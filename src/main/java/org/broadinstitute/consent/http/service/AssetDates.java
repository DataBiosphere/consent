package org.broadinstitute.consent.http.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.broadinstitute.consent.http.models.StudyAssets;

/**
 * Elasticsearch maps the asset dates below as dates, but they are free text, often in the PubMed
 * form {@code 2012 Jun 28}. The index document carries each as an ISO date, or not at all; the
 * stored value is unchanged.
 */
final class AssetDates {

  private static final String START_DATE = "startDate";
  private static final String END_DATE = "endDate";
  private static final String DATE = "date";
  private static final String MORATORIUM = "dataUse.publicationMoratorium";
  // Elasticsearch also accepts an offset without a colon, such as +0000, which ISO_OFFSET rejects.
  private static final List<DateTimeFormatter> DATE_TIMES =
      List.of(
          DateTimeFormatter.ISO_OFFSET_DATE_TIME,
          DateTimeFormatter.ISO_LOCAL_DATE_TIME,
          new DateTimeFormatterBuilder()
              .append(DateTimeFormatter.ISO_LOCAL_DATE_TIME)
              .appendOffset("+HHMM", "Z")
              .toFormatter());
  private static final Map<String, List<String>> DATE_FIELDS =
      Map.of(
          StudyAssets.BIOSPECIMENS, List.of("dateOfCollection"),
          StudyAssets.CLINICAL_TRIALS, List.of(START_DATE, END_DATE),
          StudyAssets.FUNDING, List.of(START_DATE, END_DATE),
          StudyAssets.INTELLECTUAL_PROPERTIES, List.of("filingDate", DATE),
          StudyAssets.MODELS, List.of(MORATORIUM),
          StudyAssets.PRESENTATIONS, List.of(DATE),
          StudyAssets.PUBLICATIONS, List.of("publishedDate"),
          StudyAssets.WORKSPACES, List.of(MORATORIUM));
  private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\h\\s]+");
  // A year, then an optional numeric month and day, then an optional time after a T or a space.
  private static final Pattern NUMERIC =
      Pattern.compile(
          "(\\d{4})(?:[-/.](\\d{1,2})(?:[-/.](\\d{1,2}))?)?(?:[T ](.+))?", Pattern.DOTALL);
  private static final Pattern BASIC = Pattern.compile("(\\d{4})(\\d{2})(\\d{2})");
  private static final String NEXT_PART = "%s-%02d";
  // A year, then an optional month name and day; anything after a separator, such as the end of
  // a range in "2012 Jan-Feb", is dropped. Whitespace is already collapsed to one space.
  private static final Pattern PUBMED =
      Pattern.compile(
          "(\\d{4})(?: ([A-Za-z]+)\\.?(?: (\\d{1,2}))?)?(?:[ \\-/,;].*)?", Pattern.DOTALL);
  // A month name, an optional day, then a year, as in "June 28, 2012".
  private static final Pattern MONTH_FIRST =
      Pattern.compile("([A-Za-z]+)\\.?(?: (\\d{1,2}))?,? (\\d{4})(?:[ \\-/,;].*)?", Pattern.DOTALL);
  // A day, a month name, then a year, as in "28 June 2012".
  private static final Pattern DAY_FIRST =
      Pattern.compile("(\\d{1,2}) ([A-Za-z]+)\\.?,? (\\d{4})(?:[ \\-/,;].*)?", Pattern.DOTALL);
  private static final List<String> MONTHS =
      List.of(
          "january",
          "february",
          "march",
          "april",
          "may",
          "june",
          "july",
          "august",
          "september",
          "october",
          "november",
          "december");

  private AssetDates() {}

  /** Rewrites, in place, each asset date in a dataset's index document. */
  static JsonElement normalize(JsonElement document) {
    if (!(child(document, "study") instanceof JsonObject study)
        || !(child(study, "assets") instanceof JsonObject assets)) {
      return document;
    }
    DATE_FIELDS.forEach(
        (list, fields) -> {
          // An old study can hold one asset as an object; Elasticsearch maps it like a list entry.
          JsonElement entries = assets.get(list);
          if (entries instanceof JsonObject asset) {
            fields.forEach(path -> normalizePath(asset, path));
          } else if (entries instanceof JsonArray array) {
            for (JsonElement entry : array) {
              if (entry instanceof JsonObject asset) {
                fields.forEach(path -> normalizePath(asset, path));
              }
            }
          }
        });
    return document;
  }

  private static void normalizePath(JsonObject asset, String path) {
    int dot = path.lastIndexOf('.');
    JsonElement parent = dot < 0 ? asset : child(asset, path.substring(0, dot));
    if (parent instanceof JsonObject object) {
      normalize(object, path.substring(dot + 1));
    }
  }

  private static void normalize(JsonObject asset, String field) {
    JsonElement value = asset.get(field);
    if (value instanceof JsonPrimitive text && text.isString()) {
      isoDate(text.getAsString())
          .ifPresentOrElse(date -> asset.addProperty(field, date), () -> asset.remove(field));
    } else if (value != null && !value.isJsonNull()) {
      asset.remove(field);
    }
  }

  /** The date as {@code yyyy}, {@code yyyy-MM} or {@code yyyy-MM-dd}, or empty if it has none. */
  static Optional<String> isoDate(String raw) {
    String text = SPACES.matcher(raw).replaceAll(" ").strip();
    Matcher numeric = NUMERIC.matcher(text);
    Optional<String> date = numeric.matches() ? numericDate(numeric) : Optional.empty();
    if (date.isPresent()) {
      return date;
    }
    Matcher basic = BASIC.matcher(text);
    if (basic.matches()) {
      Integer month = monthOf(basic.group(2));
      return valid(basic.group(1), month, basic.group(3))
          ? Optional.of(
              NEXT_PART.formatted(
                  NEXT_PART.formatted(basic.group(1), month), Integer.parseInt(basic.group(3))))
          : Optional.empty();
    }
    Matcher pubmed = PUBMED.matcher(text);
    if (pubmed.matches()) {
      return Optional.of(partialDate(pubmed.group(1), pubmed.group(2), pubmed.group(3)));
    }
    Matcher monthFirst = MONTH_FIRST.matcher(text);
    if (monthFirst.matches() && monthNamed(monthFirst.group(1)) != null) {
      return Optional.of(
          partialDate(monthFirst.group(3), monthFirst.group(1), monthFirst.group(2)));
    }
    Matcher dayFirst = DAY_FIRST.matcher(text);
    if (dayFirst.matches() && monthNamed(dayFirst.group(2)) != null) {
      return Optional.of(partialDate(dayFirst.group(3), dayFirst.group(2), dayFirst.group(1)));
    }
    return Optional.empty();
  }

  private static Optional<String> numericDate(Matcher numeric) {
    String year = numeric.group(1);
    Integer month = monthOf(numeric.group(2));
    String day = numeric.group(3);
    String time = numeric.group(4);
    if (!valid(year, month, day)) {
      return Optional.empty();
    }
    String date = month == null ? year : NEXT_PART.formatted(year, month);
    if (day != null) {
      date = NEXT_PART.formatted(date, Integer.parseInt(day));
    }
    return time == null || validDateTime(date + "T" + time) ? Optional.of(date) : Optional.empty();
  }

  private static String partialDate(String year, String monthName, String day) {
    Integer month = monthNamed(monthName);
    if (month == null) {
      return year;
    }
    String yearMonth = NEXT_PART.formatted(year, month);
    if (day != null && valid(year, month, day)) {
      return NEXT_PART.formatted(yearMonth, Integer.parseInt(day));
    }
    return yearMonth;
  }

  private static JsonElement child(JsonElement element, String key) {
    return element instanceof JsonObject object ? object.get(key) : null;
  }

  private static Integer monthOf(String digits) {
    return digits == null ? null : Integer.parseInt(digits);
  }

  private static Integer monthNamed(String name) {
    if (name == null || name.length() < 3) {
      return null;
    }
    String lower = name.toLowerCase(Locale.ROOT);
    for (int i = 0; i < MONTHS.size(); i++) {
      if (MONTHS.get(i).startsWith(lower)) {
        return i + 1;
      }
    }
    return null;
  }

  private static boolean valid(String year, Integer month, String day) {
    if (month == null) {
      return true;
    }
    if (month < 1 || month > 12) {
      return false;
    }
    return day == null
        || YearMonth.of(Integer.parseInt(year), month).isValidDay(Integer.parseInt(day));
  }

  private static boolean validDateTime(String text) {
    for (DateTimeFormatter format : DATE_TIMES) {
      try {
        format.parse(text);
        return true;
      } catch (DateTimeParseException e) {
        // Try the next form.
      }
    }
    return false;
  }
}
