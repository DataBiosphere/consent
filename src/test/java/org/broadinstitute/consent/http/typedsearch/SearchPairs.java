package org.broadinstitute.consent.http.typedsearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Reads the search pair catalog: in each file, the raw ES requests that duos-ui and the dashboards
 * send today, and the pairs that match each request with its typed search request or its dashboard
 * method.
 */
final class SearchPairs {

  private static final String ROOT = "fixtures/search-pairs";
  private static final Set<String> CLAUSES = Set.of("term", "terms", "match", "match_phrase");

  private SearchPairs() {}

  /** One pair, with {@code eachSort} expanded: the file, the ES request it names, and the pair. */
  record Pair(String file, String id, JsonNode request, JsonNode node) {

    JsonNode typed() {
      return node.get("typed");
    }

    @Override
    public String toString() {
      return file + " " + id;
    }
  }

  /** The catalog files, by name. */
  static Map<String, JsonNode> files() throws IOException, URISyntaxException {
    Path root =
        Path.of(
            Objects.requireNonNull(SearchPairs.class.getClassLoader().getResource(ROOT)).toURI());
    Map<String, JsonNode> files = new LinkedHashMap<>();
    try (Stream<Path> paths = Files.list(root)) {
      for (Path file : paths.filter(f -> f.toString().endsWith(".json")).sorted().toList()) {
        files.put(
            file.getFileName().toString(),
            TypedSearchFixtures.MAPPER.readTree(Files.readString(file)));
      }
    }
    return files;
  }

  /**
   * The pairs of every file. A pair with {@code eachSort} becomes one pair for each key, which
   * sorts ascending by it in the typed request and in the browser.
   */
  static List<Pair> pairs() throws IOException, URISyntaxException {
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
  static List<String> searchTexts(JsonNode body) {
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
  static Set<String> clauseValues(JsonNode body, String field) {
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
