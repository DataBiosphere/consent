package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.service.search.DatasetSearchKey;
import org.broadinstitute.consent.http.service.search.SearchValueType;

/** Reads the Elasticsearch side of a pair into a {@link SideResult}. */
public final class EsSide {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String EXACT_SUBFIELD = ".keyword";

  private EsSide() {}

  /**
   * Adds the ES sort of the typed sort when the body has none, then the dataset id tie-break as the
   * last sort entry of a dataset body. The body is not changed.
   */
  public static ObjectNode withTieBreak(JsonNode esBody, JsonNode typed) {
    ObjectNode body = esBody.deepCopy();
    ArrayNode sort = MAPPER.createArrayNode();
    if (body.has("sort")) {
      JsonNode existing = body.get("sort");
      if (existing.isArray()) {
        sort.addAll((ArrayNode) existing);
      } else {
        sort.add(existing);
      }
    }
    if (!body.has("sort") && typed.has("sort")) {
      JsonNode typedSort = typed.get("sort");
      Arrays.stream(DatasetSearchKey.values())
          .filter(k -> k.key().equals(typedSort.path("key").asText()))
          .findFirst()
          .ifPresent(
              k -> {
                String path =
                    k.paths().get(0) + (k.type() == SearchValueType.TEXT ? EXACT_SUBFIELD : "");
                sort.addObject()
                    .putObject(path)
                    .put("order", typedSort.path("order").asText("asc"));
              });
    }
    if (!"studies".equals(typed.path("view").asText("datasets"))) {
      sort.addObject().putObject("datasetId").put("order", "asc");
    }
    body.set("sort", sort);
    return body;
  }

  /**
   * @param raw The raw ES response
   * @param typed The typed request, for its view
   * @param esBody The ES request body, which names the field of each aggregation
   */
  public static SideResult read(String raw, JsonNode typed, JsonNode esBody) {
    JsonNode response;
    try {
      response = MAPPER.readTree(raw);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("The ES response is not JSON");
    }
    String view = typed.path("view").asText();
    if ("counts".equals(view)) {
      return new SideResult(List.of(), null, Map.of(), counts(response), false);
    }
    boolean studies = "studies".equals(view);
    List<String> ids = new ArrayList<>();
    Long total = null;
    boolean lowerBound = false;
    if (studies) {
      JsonNode agg = response.path("aggregations");
      if (agg.has("studies")) {
        for (JsonNode b : agg.path("studies").path("buckets")) {
          JsonNode bucketKey = b.path("key");
          ids.add(normalise(bucketKey.isObject() ? bucketKey.path("study_id") : bucketKey));
        }
      } else {
        // The study page body names its study in a top_hits aggregation, not in buckets.
        for (JsonNode hit : agg.path("study_details").path("hits").path("hits")) {
          ids.add(normalise(hit.path("_source").path("study").path("studyId")));
        }
      }
      if (agg.path("total_studies").has("value")) {
        total = agg.path("total_studies").get("value").asLong();
      }
    } else {
      for (JsonNode hit : response.path("hits").path("hits")) {
        ids.add(normalise(hit.path("_id")));
      }
      JsonNode t = response.path("hits").path("total");
      total =
          t.isNumber() ? Long.valueOf(t.asLong()) : t.has("value") ? t.get("value").asLong() : null;
      lowerBound = "gte".equals(t.path("relation").asText());
    }
    Map<String, Map<String, Long>> facets = new LinkedHashMap<>();
    response
        .path("aggregations")
        .fields()
        .forEachRemaining(
            e -> {
              if (studies && (e.getKey().equals("studies") || e.getKey().equals("total_studies"))) {
                return;
              }
              JsonNode buckets = e.getValue().path("buckets");
              if (!buckets.isArray()) {
                return;
              }
              Map<String, Long> counts = new LinkedHashMap<>();
              buckets.forEach(
                  b ->
                      counts.put(
                          b.has("key_as_string")
                              ? b.path("key_as_string").asText()
                              : b.path("key").asText(),
                          b.path("doc_count").asLong()));
              facets.put(facetKey(e.getKey(), esBody), counts);
            });
    return new SideResult(ids, total, facets, Map.of(), false, lowerBound);
  }

  /**
   * The totals that the ES response gives directly: {@code studies} from the {@code total_studies}
   * cardinality and {@code datasets} from the {@code datasets_count} filter. The browser builds the
   * asset totals from the study documents, which this reader does not do yet, so they are absent.
   */
  private static Map<String, Long> counts(JsonNode response) {
    JsonNode agg = response.path("aggregations");
    Map<String, Long> totals = new LinkedHashMap<>();
    if (agg.path("total_studies").has("value")) {
      totals.put("studies", agg.path("total_studies").get("value").asLong());
    }
    if (agg.path("datasets_count").has("doc_count")) {
      totals.put("datasets", agg.path("datasets_count").get("doc_count").asLong());
    }
    return totals;
  }

  private static String normalise(JsonNode id) {
    try {
      return String.valueOf(Integer.parseInt(id.asText()));
    } catch (NumberFormatException e) {
      throw new IllegalStateException("An ES id is not an integer");
    }
  }

  private static String facetKey(String aggName, JsonNode esBody) {
    String field = esBody.path("aggs").path(aggName).path("terms").path("field").asText("");
    String path =
        field.endsWith(EXACT_SUBFIELD)
            ? field.substring(0, field.length() - EXACT_SUBFIELD.length())
            : field;
    return Arrays.stream(DatasetSearchKey.values())
        .filter(k -> k.paths().contains(path))
        .map(DatasetSearchKey::key)
        .findFirst()
        .orElse(aggName);
  }

  public static SideResult readDashboard(Object esValue) {
    return SideResult.dashboard(esValue);
  }
}
