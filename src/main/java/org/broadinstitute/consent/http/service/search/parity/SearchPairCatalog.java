package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Reads the search pair catalog: in each file, the raw ES requests that duos-ui and the dashboards
 * send today, and the pairs that match each request with its typed search request or its dashboard
 * method.
 */
public final class SearchPairCatalog {

  private static final String ROOT = "search-pairs";
  private static final List<String> FILES =
      List.of(
          "asset-tabs.json",
          "dashboards.json",
          "datasets-tab.json",
          "option-corpus.json",
          "studies-tab.json",
          "study-page.json",
          "submissions.json",
          "tab-counts.json",
          "v1-callers.json");
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final Set<String> CLAUSES = Set.of("term", "terms", "match", "match_phrase");

  private SearchPairCatalog() {}

  /** One pair, with {@code eachSort} expanded: the file, the ES request it names, and the pair. */
  public record Pair(String file, String id, JsonNode request, JsonNode node) {

    public JsonNode typed() {
      return node.get("typed");
    }

    @Override
    public String toString() {
      return file + " " + id;
    }
  }

  /** The catalog files, by name, read from the class path. */
  public static Map<String, JsonNode> files() throws IOException {
    Map<String, JsonNode> files = new LinkedHashMap<>();
    for (String name : FILES) {
      try (InputStream in = SearchPairCatalog.class.getResourceAsStream("/" + ROOT + "/" + name)) {
        if (in == null) {
          throw new IOException("Search pair file is missing: " + name);
        }
        files.put(name, MAPPER.readTree(in));
      }
    }
    return files;
  }

  /**
   * The pairs of every file. A pair with {@code eachSort} becomes one pair for each key, which
   * sorts ascending by it in the typed request and in the browser.
   */
  public static List<Pair> pairs() throws IOException {
    List<Pair> pairs = new ArrayList<>();
    for (Map.Entry<String, JsonNode> file : files().entrySet()) {
      for (JsonNode node : file.getValue().path("pairs")) {
        JsonNode request = file.getValue().path("requests").get(node.path("es").asText());
        String id = node.path("id").asText();
        if (!node.path("eachSort").isArray()
            || node.path("eachSort").isEmpty()
            || !(node.get("typed") instanceof ObjectNode)) {
          pairs.add(new Pair(file.getKey(), id, request, node));
          continue;
        }
        for (JsonNode key : node.get("eachSort")) {
          ObjectNode one = node.deepCopy();
          one.remove("eachSort");
          ((ObjectNode) one.get("typed"))
              .putObject("sort")
              .put("key", key.asText())
              .put("order", "asc");
          if (one.get("browser") instanceof ObjectNode browser) {
            browser.putObject("sort").put("field", key.asText()).put("order", "asc");
          }
          pairs.add(new Pair(file.getKey(), id + "-" + key.asText(), request, one));
        }
      }
    }
    return pairs;
  }

  /** The texts of every {@code multi_match} clause in an ES body: the search box of duos-ui. */
  public static List<String> searchTexts(JsonNode body) {
    List<String> texts = new ArrayList<>();
    collect(body, texts);
    return texts;
  }

  private static void collect(JsonNode node, List<String> texts) {
    if (node.isObject()) {
      node.properties()
          .forEach(
              e -> {
                if ("multi_match".equals(e.getKey())) {
                  texts.add(e.getValue().path("query").asText());
                } else {
                  collect(e.getValue(), texts);
                }
              });
    } else if (node instanceof ArrayNode array) {
      array.forEach(n -> collect(n, texts));
    }
  }

  /** The values that the term, terms, match and match_phrase clauses of an ES body give a field. */
  public static Set<String> clauseValues(JsonNode body, String field) {
    Set<String> values = new HashSet<>();
    collect(body, field, values);
    return values;
  }

  private static void collect(JsonNode node, String field, Set<String> values) {
    if (node.isObject()) {
      node.properties()
          .forEach(
              e -> {
                JsonNode value = e.getValue().path(field);
                if (CLAUSES.contains(e.getKey()) && !value.isMissingNode()) {
                  (value.isArray() ? value : List.of(value)).forEach(v -> values.add(v.asText()));
                } else {
                  collect(e.getValue(), field, values);
                }
              });
    } else if (node instanceof ArrayNode array) {
      array.forEach(n -> collect(n, field, values));
    }
  }
}
