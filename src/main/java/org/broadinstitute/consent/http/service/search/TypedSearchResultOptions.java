package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.TypedSearchException.badRequest;
import static org.broadinstitute.consent.http.service.search.TypedSearchException.echoed;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.isString;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.known;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.object;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.onlyFields;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.requiredKey;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.wholeNumber;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * Reads the {@code facets}, {@code sort} and {@code page} of a typed search request (typed search
 * contract, sections 2, 5 and 6).
 */
final class TypedSearchResultOptions {

  private static final Pattern POSITIVE_DIGITS = Pattern.compile("\\d+");

  private final TypedSearchLimits limits;

  TypedSearchResultOptions(TypedSearchLimits limits) {
    this.limits = limits;
  }

  /**
   * @param keys The facet keys of the request, a function that throws {@link SearchFieldException}
   *     for a key not permitted
   * @param target The view or the asset type, for a message
   */
  List<TypedSearchRequest.Facet> facets(
      JsonElement value, Function<String, SearchKey> keys, String target) {
    if (value == null) {
      return List.of();
    }
    if (!value.isJsonArray()) {
      throw badRequest("Field facets must be a list");
    }
    List<TypedSearchRequest.Facet> facets = new ArrayList<>();
    for (JsonElement element : value.getAsJsonArray()) {
      JsonObject facet = object(element, "Each facet must be an object");
      String name = requiredKey(facet, "facet");
      onlyFields(facet, Set.of("key", "size"), "facet " + echoed(name));
      SearchKey key =
          known(keys, name, "Unknown facet key for %s: %s".formatted(target, echoed(name)));
      if (facets.stream().anyMatch(other -> other.key() == key)) {
        throw badRequest("Facet key repeated: " + echoed(name));
      }
      int size = Math.min(TypedSearchRequest.DEFAULT_FACET_SIZE, limits.maxFacetSize());
      if (facet.has("size")) {
        Long requested = wholeNumber(facet.get("size"));
        if (requested == null || requested < 1 || requested > limits.maxFacetSize()) {
          throw badRequest(
              "Facet size must be 1 to %d: %s".formatted(limits.maxFacetSize(), echoed(name)));
        }
        size = requested.intValue();
      }
      facets.add(new TypedSearchRequest.Facet(key, size));
    }
    return facets;
  }

  /**
   * @param keys The sort keys of the request
   * @param target The view or the asset type, for a message
   */
  static TypedSearchRequest.Sort sort(
      JsonElement value, Function<String, SearchKey> keys, String target) {
    if (value == null) {
      return null;
    }
    JsonObject sort = object(value, "Field sort must be an object");
    String name = requiredKey(sort, "sort");
    onlyFields(sort, Set.of("key", "order"), "sort");
    SearchKey key =
        known(keys, name, "Unknown sort key for %s: %s".formatted(target, echoed(name)));
    boolean descending = false;
    if (sort.has("order")) {
      JsonElement order = sort.get("order");
      if (!isString(order) || !Set.of("asc", "desc").contains(order.getAsString())) {
        throw badRequest("Sort order must be asc or desc");
      }
      // A sort order, not a cryptographic key.
      // nosemgrep: gitlab.find_sec_bugs.HARD_CODE_KEY-4
      descending = "desc".equals(order.getAsString());
    }
    return new TypedSearchRequest.Sort(key, descending);
  }

  TypedSearchRequest.Page page(JsonElement value) {
    if (value == null) {
      return new TypedSearchRequest.Page(0, defaultPageLimit());
    }
    JsonObject page = object(value, "Field page must be an object");
    onlyFields(page, Set.of("offset", "limit"), "page");
    long offset = page.has("offset") ? offset(page.get("offset")) : 0;
    int limit = defaultPageLimit();
    if (page.has("limit")) {
      Long requested = wholeNumber(page.get("limit"));
      if (requested == null || requested < 0) {
        throw badRequest("page.limit must be a whole number of 0 or more");
      }
      if (requested > limits.maxPageLimit()) {
        throw badRequest("page.limit must be %d or less".formatted(limits.maxPageLimit()));
      }
      limit = requested.intValue();
    }
    return new TypedSearchRequest.Page(offset, limit);
  }

  /** A configured limit below the default of the contract also caps the default. */
  private int defaultPageLimit() {
    return Math.min(TypedSearchRequest.DEFAULT_PAGE_LIMIT, limits.maxPageLimit());
  }

  /**
   * The contract gives the offset no upper limit. An offset past the range of a long points past
   * every result, so it reads as the largest long and gives an empty page.
   */
  private static long offset(JsonElement value) {
    Long requested = wholeNumber(value);
    if (requested == null
        && value instanceof JsonPrimitive primitive
        && primitive.isNumber()
        && POSITIVE_DIGITS.matcher(primitive.getAsString()).matches()) {
      return Long.MAX_VALUE;
    }
    if (requested == null || requested < 0) {
      throw badRequest("page.offset must be a whole number of 0 or more");
    }
    return requested;
  }
}
