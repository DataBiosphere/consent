package org.broadinstitute.consent.http.service;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Elasticsearch maps {@code study.assets.publications.publishedDate} as a date, but the field is
 * free text, often in the PubMed form {@code 2012 Jun 28}. The index document carries it as an ISO
 * date, or not at all; the stored value is unchanged.
 */
final class PublishedDates {

  private static final String PUBLISHED_DATE = "publishedDate";
  private static final Pattern SPACES = Pattern.compile("[\\p{Z}\\h\\s]+");
  private static final Pattern ISO = Pattern.compile("(\\d{4})(?:-(\\d{2})(?:-(\\d{2}))?)?");
  private static final Pattern ISO_DATE_TIME = Pattern.compile("\\d{4}-\\d{2}-\\d{2}T.+");
  // A year, then an optional month name and day; anything after a separator, such as the end of
  // a range in "2012 Jan-Feb", is dropped. Whitespace is already collapsed to one space.
  private static final Pattern PUBMED =
      Pattern.compile(
          "(\\d{4})(?: ([A-Za-z]+)\\.?(?: (\\d{1,2}))?)?(?:[ \\-/,;].*)?", Pattern.DOTALL);
  // A month name, an optional day, then a year, as in "June 28, 2012".
  private static final Pattern MONTH_FIRST =
      Pattern.compile("([A-Za-z]+)\\.?(?: (\\d{1,2}))?,? (\\d{4})(?:[ \\-/,;].*)?", Pattern.DOTALL);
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

  private PublishedDates() {}

  /** Rewrites, in place, each publication's published date in a dataset's index document. */
  static JsonElement normalize(JsonElement document) {
    if (!(child(document, "study") instanceof JsonObject study)
        || !(child(study, "assets") instanceof JsonObject assets)
        || !(assets.get("publications") instanceof JsonArray publications)) {
      return document;
    }
    for (JsonElement publication : publications) {
      if (publication instanceof JsonObject entry && entry.has(PUBLISHED_DATE)) {
        JsonElement value = entry.get(PUBLISHED_DATE);
        if (value instanceof JsonPrimitive text && text.isString()) {
          isoDate(text.getAsString())
              .ifPresentOrElse(
                  date -> entry.addProperty(PUBLISHED_DATE, date),
                  () -> entry.remove(PUBLISHED_DATE));
        } else if (!value.isJsonNull()) {
          entry.remove(PUBLISHED_DATE);
        }
      }
    }
    return document;
  }

  /** The date as {@code yyyy}, {@code yyyy-MM} or {@code yyyy-MM-dd}, or empty if it has none. */
  static Optional<String> isoDate(String raw) {
    String text = SPACES.matcher(raw).replaceAll(" ").strip();
    Matcher iso = ISO.matcher(text);
    if (iso.matches() && valid(iso.group(1), monthOf(iso.group(2)), iso.group(3))) {
      return Optional.of(text);
    }
    if (ISO_DATE_TIME.matcher(text).matches() && validDateTime(text)) {
      return Optional.of(text.substring(0, 10));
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
    return Optional.empty();
  }

  private static String partialDate(String year, String monthName, String day) {
    Integer month = monthNamed(monthName);
    if (month == null) {
      return year;
    }
    String yearMonth = "%s-%02d".formatted(year, month);
    if (day != null && valid(year, month, day)) {
      return "%s-%02d".formatted(yearMonth, Integer.parseInt(day));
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
    for (DateTimeFormatter format :
        List.of(DateTimeFormatter.ISO_OFFSET_DATE_TIME, DateTimeFormatter.ISO_LOCAL_DATE_TIME)) {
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
