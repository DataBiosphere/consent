package org.broadinstitute.consent.http.typedsearch;

import static org.broadinstitute.consent.http.typedsearch.TypedSearchFixtures.fields;
import static org.broadinstitute.consent.http.typedsearch.TypedSearchFixtures.names;
import static org.broadinstitute.consent.http.typedsearch.TypedSearchFixtures.projection;
import static org.broadinstitute.consent.http.typedsearch.TypedSearchFixtures.strings;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Checks the body of a typed search response against the contract ({@code
 * docs/plans/typed-search-contract.md}): the page, the total, the row fields of the projection, the
 * asset key, the facets, and the totals of the counts view.
 */
final class TypedSearchResponseCheck {

  private static final int DEFAULT_LIMIT = 25;

  private static final List<String> ACCESS_MANAGEMENT = List.of("controlled", "open", "external");

  private TypedSearchResponseCheck() {}

  /** Adds each rule of the contract that the body breaks to {@code errors}. */
  static void checkBody(JsonNode request, Set<String> roles, JsonNode body, List<String> errors) {
    // Null: the chaired DACs are not known, as in the request check's 4-argument form.
    checkBody(request, roles, null, body, errors);
  }

  /**
   * Adds each rule of the contract that the body breaks to {@code errors}. {@code chairDacIds} are
   * the DACs that the user chairs: roles are per DAC, so a {@code dacTable} row of another DAC,
   * where the user is a Member, has the {@code dacTable} fields without the personal fields that
   * the registry's {@code dacTableMemberOmits} lists (registry section 5). An Admin gets {@code
   * dacTable} in each row.
   */
  static void checkBody(
      JsonNode request,
      Set<String> roles,
      Set<String> chairDacIds,
      JsonNode body,
      List<String> errors) {
    String viewName = request.path("view").asText();
    JsonNode view = TypedSearchFixtures.registry().get(viewName);
    if (view == null || request.path("scope").size() != 1) {
      errors.add("the request has no known view or no single scope; see TypedSearchRequestTest");
      return;
    }
    if (view.has("assetTypes")
        && !view.path("assetTypes").has(request.path("assetType").asText())) {
      errors.add("the request has no known assetType; see TypedSearchRequestTest");
      return;
    }
    if (!viewName.equals(body.path("view").asText())) {
      errors.add("body.view must be " + viewName);
    }
    if (view.has("totals")) {
      fields(body, Set.of("view", "totals"), Set.of("view", "totals"), "body", errors);
      if (!strings(view.get("totals")).equals(names(body.path("totals")))) {
        errors.add("totals must have exactly the totals of the counts view");
      }
      body.path("totals")
          .forEach(
              t -> {
                if (!isLong(t) || t.asLong() < 0) {
                  errors.add("a total must be a whole number, 0 or more");
                }
              });
      return;
    }
    fields(
        body,
        Set.of("view", "total", "page", "results", "facets"),
        Set.of("view", "total", "page", "results"),
        "body",
        errors);
    // The offset has no upper limit (contract section 6), so it is compared as a BigInteger.
    JsonNode requested = request.path("page").path("offset");
    BigInteger offset =
        requested.isIntegralNumber() ? requested.bigIntegerValue() : BigInteger.ZERO;
    int limit = request.path("page").path("limit").asInt(DEFAULT_LIMIT);
    JsonNode page = body.path("page");
    if (!page.isObject()
        || !names(page).equals(Set.of("offset", "limit"))
        || !page.path("offset").isIntegralNumber()
        || !isLong(page.path("limit"))
        || !page.path("offset").bigIntegerValue().equals(offset)
        || page.path("limit").asLong() != limit) {
      errors.add("body.page must be the page of the request");
    }
    JsonNode total = body.path("total");
    JsonNode results = body.path("results");
    if (!isLong(total) || total.asLong() < 0) {
      errors.add("body.total must be a whole number, 0 or more");
    }
    if (!results.isArray()) {
      errors.add("results must be a list");
      return;
    }
    if (isLong(total)
        && total.asLong() >= 0
        && (results.size() > limit
            || BigInteger.valueOf(results.size())
                    .compareTo(
                        BigInteger.valueOf(total.asLong()).subtract(offset).max(BigInteger.ZERO))
                > 0)) {
      errors.add("results must hold at most limit rows, and at most total minus offset");
    }
    Set<String> projected = rowFields(request, view, roles, chairDacIds);
    boolean perDac =
        !view.has("assetTypes")
            && !roles.contains("ADMIN")
            && chairDacIds != null
            && "dacTable"
                .equals(
                    projection(
                        request,
                        view,
                        request.path("scope").fieldNames().next(),
                        roles,
                        chairDacIds));
    Set<String> memberRow = new HashSet<>(projected);
    memberRow.removeAll(strings(view.get("dacTableMemberOmits")));
    String assetType = request.path("assetType").asText(null);
    for (JsonNode row : results) {
      if (!row.isObject()) {
        errors.add("each row must be an object");
        continue;
      }
      Set<String> allowed =
          perDac && !chairDacIds.contains(row.path("dacId").asText()) ? memberRow : projected;
      Set<String> paths = new HashSet<>();
      flatten("", row, allowed, paths);
      paths.removeAll(allowed);
      if (!paths.isEmpty()) {
        errors.add("row fields outside the projection: " + paths);
      }
      if (hasNoValue(row, "")) {
        errors.add(
            "a field without a value is absent, not null, empty text, or an empty list or object"
                + " (contract section 7)");
      }
      JsonNode dataUse = row.path("dataUse");
      if (allowed.contains("dataUse")
          && !(dataUse.isObject()
              && names(dataUse).equals(Set.of("primary", "secondary"))
              && isCodeList(dataUse.path("primary"))
              && isCodeList(dataUse.path("secondary")))) {
        errors.add(
            "dataUse is always { primary: [...], secondary: [...] } of { code, description }"
                + " (contract section 7)");
      }
      checkAccessManagement(row, errors);
      if (assetType != null) {
        checkAssetKey(row, view.path("assetTypes").get(assetType), errors);
      }
    }
    checkFacetBody(request.path("facets"), body.path("facets"), errors);
  }

  /** A row that has accessManagement holds one of the three stored values. */
  private static void checkAccessManagement(JsonNode row, List<String> errors) {
    JsonNode value = row.get("accessManagement");
    if (value != null && !(value.isTextual() && ACCESS_MANAGEMENT.contains(value.asText()))) {
      errors.add("accessManagement must be one of " + ACCESS_MANAGEMENT);
    }
  }

  /** A whole JSON number that fits in a long, so that asLong does not wrap. */
  private static boolean isLong(JsonNode node) {
    return node.isIntegralNumber() && node.canConvertToLong();
  }

  /** A list of data use codes: each item is { code, description }, both as text. */
  private static boolean isCodeList(JsonNode list) {
    if (!list.isArray()) {
      return false;
    }
    for (JsonNode item : list) {
      if (!item.isObject()
          || !Set.of("code", "description").containsAll(names(item))
          || !item.path("code").isTextual()
          || item.has("description") && !item.get("description").isTextual()) {
        return false;
      }
    }
    return true;
  }

  /** The value of a bucket as UTF-8 bytes, which the contract compares unsigned ("C"). */
  private static byte[] bytes(JsonNode bucket) {
    return bucket.path("value").asText().getBytes(StandardCharsets.UTF_8);
  }

  /**
   * Whether a value under {@code node} stands in for a missing value: {@code null}, empty text, or
   * an empty list or object. The two lists of {@code dataUse} are the one exception (contract
   * section 7), so they may be empty; the items in them may not. A list item has the path of its
   * list with {@code []} added.
   */
  private static boolean hasNoValue(JsonNode node, String path) {
    if (node.isNull() || node.isTextual() && node.asText().isEmpty()) {
      return true;
    }
    if (node.isContainerNode()
        && node.isEmpty()
        && !path.equals("dataUse.primary")
        && !path.equals("dataUse.secondary")) {
      return true;
    }
    if (node.isObject()) {
      for (var e : node.properties()) {
        String child = path.isEmpty() ? e.getKey() : path + "." + e.getKey();
        if (hasNoValue(e.getValue(), child)) {
          return true;
        }
      }
    } else {
      for (JsonNode child : node) {
        if (hasNoValue(child, path + "[]")) {
          return true;
        }
      }
    }
    return false;
  }

  private static void checkAssetKey(JsonNode row, JsonNode asset, List<String> errors) {
    for (String field : List.of("studyId", "studyName", "assetKey")) {
      if (!row.has(field)) {
        errors.add("an asset row needs " + field);
      }
    }
    String key = row.path("assetKey").asText();
    String form = asset.path("assetKey").asText();
    JsonNode id = row.path(asset.path("idField").asText());
    if (!key.matches(form + ":\\d+")) {
      errors.add("assetKey " + key + " must be " + form + ":<n>");
    } else if ("id".equals(form) && (!id.isInt() || !key.equals("id:" + id.asInt()))) {
      errors.add("assetKey " + key + " must use the record id of the row");
    }
  }

  private static void checkFacetBody(JsonNode requested, JsonNode facets, List<String> errors) {
    Set<String> keys = new HashSet<>();
    requested.forEach(f -> keys.add(f.path("key").asText()));
    if (!facets.isMissingNode() && !facets.isObject()) {
      errors.add("body.facets must be an object");
      return;
    }
    if (!keys.equals(names(facets))) {
      errors.add("body.facets must have one entry for each requested facet key");
      return;
    }
    for (JsonNode facet : requested) {
      JsonNode buckets = facets.get(facet.path("key").asText());
      int size = facet.path("size").asInt(TypedSearchFixtures.DEFAULT_FACET_SIZE);
      if (buckets == null || !buckets.isArray()) {
        errors.add("facet " + facet.path("key").asText() + " must be a list of buckets");
        continue;
      }
      if (buckets.size() > size) {
        errors.add("facet " + facet.path("key").asText() + " has more buckets than its size");
        continue;
      }
      JsonNode previous = null;
      Set<String> values = new HashSet<>();
      for (JsonNode bucket : buckets) {
        fields(bucket, Set.of("value", "count"), Set.of("value", "count"), "bucket", errors);
        if (!bucket.path("value").isTextual()
            || bucket.path("value").asText().isEmpty()
            || !isLong(bucket.path("count"))
            || bucket.path("count").asLong() < 1) {
          errors.add("a bucket has a value that is non-empty text and a count of 1 or more");
        } else if (!values.add(bucket.path("value").asText())) {
          errors.add("facet " + facet.path("key").asText() + " has a bucket value more than once");
        }
        if (previous != null
            && (previous.path("count").asLong() < bucket.path("count").asLong()
                || previous.path("count").asLong() == bucket.path("count").asLong()
                    && Arrays.compareUnsigned(bytes(previous), bytes(bucket)) > 0)) {
          errors.add("buckets must be by count descending, then by value");
        }
        previous = bucket;
      }
    }
  }

  private static Set<String> rowFields(
      JsonNode request, JsonNode view, Set<String> roles, Set<String> chairDacIds) {
    if (view.has("assetTypes")) {
      Set<String> fields = new HashSet<>(strings(view.get("rowFields")));
      fields.addAll(
          strings(view.path("assetTypes").path(request.path("assetType").asText()).get("fields")));
      return fields;
    }
    String scope = request.path("scope").fieldNames().next();
    return strings(
        view.path("projections").get(projection(request, view, scope, roles, chairDacIds)));
  }

  /**
   * Adds the path of each field in the row. A property name with a dot is quoted, so that a flat
   * {@code "study.studyName"} key never matches the nested {@code study.studyName} of the registry.
   */
  private static void flatten(String prefix, JsonNode node, Set<String> allowed, Set<String> out) {
    node.properties()
        .forEach(
            e -> {
              if (e.getKey().contains(".")) {
                out.add(prefix + "\"" + e.getKey() + "\"");
                return;
              }
              String path = prefix + e.getKey();
              boolean nested =
                  e.getValue().isObject()
                      && allowed.stream().anyMatch(a -> a.startsWith(path + "."));
              if (nested) {
                flatten(path + ".", e.getValue(), allowed, out);
              } else {
                out.add(path);
              }
            });
  }
}
