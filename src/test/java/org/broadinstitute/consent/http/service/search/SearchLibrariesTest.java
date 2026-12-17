package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;
import org.junit.jupiter.api.Test;

class SearchLibrariesTest {

  @Test
  void theFullLibraryAndTerraHaveNoRule() {
    assertInstanceOf(VisibleDatasetRules.FullLibrary.class, SearchLibraries.scope(null, 3));
    assertInstanceOf(VisibleDatasetRules.FullLibrary.class, SearchLibraries.scope("terra", 3));
  }

  @Test
  void myInstitutionUsesTheInstitutionOfTheCaller() {
    assertEquals(
        new VisibleDatasetRules.Library(Set.of(), Set.of(), 3),
        SearchLibraries.scope(SearchLibraries.MY_INSTITUTION, 3));
  }

  @Test
  void aBrandedLibraryIgnoresTheInstitutionOfTheCaller() {
    assertEquals(
        new VisibleDatasetRules.Library(Set.of("CERA"), Set.of(), null),
        SearchLibraries.scope("cera", 3));
    assertEquals(
        new VisibleDatasetRules.Library(Set.of(), Set.of(), Set.of(), null, true),
        SearchLibraries.scope("openaccess", 3));
  }

  @Test
  void aKeyThatIsNotALibraryFails() {
    assertThrows(IllegalArgumentException.class, () -> SearchLibraries.scope("unknown", 3));
  }

  /** Each library of the registry has its rules here; CI runs this without a duos-ui checkout. */
  @Test
  void theRulesAreThoseOfTheRegistry() throws IOException, URISyntaxException {
    Map<String, SearchLibraries.Rules> registryRules = registryRules();

    Set<String> registryKeys = new HashSet<>(registryRules.keySet());
    registryKeys.add(SearchLibraries.MY_INSTITUTION);
    assertEquals(SearchLibraries.KEYS, registryKeys);
    registryRules.forEach(
        (key, rules) ->
            assertEquals(
                rules.fullLibrary()
                    ? new VisibleDatasetRules.FullLibrary()
                    : new VisibleDatasetRules.Library(
                        rules.studyTags(),
                        rules.datasetTags(),
                        rules.institutionNames(),
                        null,
                        rules.openAccess()),
                SearchLibraries.scope(key, 3),
                key));
  }

  /**
   * The registry must have the rules of each library of a duos-ui checkout, so that a new brand
   * fails this test before rollout. The test reads {@code ../duos-ui}, or the {@code duos.ui.dir}
   * property, and is skipped where neither exists, as in the Consent CI.
   */
  @Test
  void theRegistryHasTheRulesOfTheDuosUiLibraries() throws IOException, URISyntaxException {
    Path source =
        Path.of(System.getProperty("duos.ui.dir", "../duos-ui"), "src/libs/libraryVersions.ts");
    assumeTrue(Files.isRegularFile(source), "No duos-ui checkout at " + source);

    String text = Files.readString(source);
    Matcher helper = TAGS_QUERY.matcher(text);
    assertTrue(
        helper.find() && helper.group().contains("[StudyDataEsFields.TAGS_KEYWORD]: tags"),
        "tagsQuery no longer matches the study tags; update parse()");
    assertEquals(parse(text), registryRules(), "Update " + REGISTRY);
  }

  private static final ObjectMapper MAPPER =
      new ObjectMapper()
          .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
  private static final Set<String> RULE_FIELDS =
      Set.of("studyTags", "datasetTags", "institutionNames", "openAccess", "fullLibrary");
  private static final String REGISTRY = "fixtures/search-libraries/rules.json";

  private static Map<String, SearchLibraries.Rules> registryRules()
      throws IOException, URISyntaxException {
    Path path =
        Path.of(
            Objects.requireNonNull(SearchLibrariesTest.class.getClassLoader().getResource(REGISTRY))
                .toURI());
    Map<String, SearchLibraries.Rules> rules = new HashMap<>();
    MAPPER
        .readTree(Files.readString(path))
        .get("libraries")
        .properties()
        .forEach(
            entry -> {
              Set<String> fields = new HashSet<>();
              entry.getValue().fieldNames().forEachRemaining(fields::add);
              fields.removeAll(RULE_FIELDS);
              assertEquals(Set.of(), fields, "Unknown rule in " + REGISTRY + ": " + entry.getKey());
              rules.put(
                  entry.getKey(),
                  new SearchLibraries.Rules(
                      texts(entry.getValue(), "studyTags"),
                      texts(entry.getValue(), "datasetTags"),
                      texts(entry.getValue(), "institutionNames"),
                      entry.getValue().path("openAccess").asBoolean(),
                      entry.getValue().path("fullLibrary").asBoolean()));
            });
    return rules;
  }

  private static Set<String> texts(JsonNode library, String field) {
    Set<String> texts = new HashSet<>();
    library.path(field).forEach(text -> texts.add(text.asText()));
    return Set.copyOf(texts);
  }

  private static final Pattern TAGS_QUERY =
      Pattern.compile("const tagsQuery = [^\\n]*\\n(?:(?!\\n}\\)).)*", Pattern.DOTALL);
  private static final Pattern ENTRY = Pattern.compile("(?m)^ {4}'([^']+)': \\{$");
  private static final Pattern TAG_LIST =
      Pattern.compile(
          "tagsQuery\\(((?:\\s*'(?:[^'\\\\]|\\\\.)*',?)+)\\s*\\)"
              + "|\\[StudyDataEsFields\\.TAGS_KEYWORD]: \\[([^]]*)]"
              + "|'data\\.tags\\.keyword': \\[([^]]*)]");
  private static final Pattern INSTITUTION =
      Pattern.compile("'submitter\\.institution\\.name': '((?:[^'\\\\]|\\\\.)*)'");
  private static final Pattern TEXT = Pattern.compile("'((?:[^'\\\\]|\\\\.)*)'");
  private static final Pattern OPEN_ACCESS =
      Pattern.compile("accessManagement: 'open'", Pattern.LITERAL);

  /** The rules of each library entry; a query shape that the parser does not know fails. */
  private static Map<String, SearchLibraries.Rules> parse(String source) {
    Map<String, SearchLibraries.Rules> rules = new HashMap<>();
    Matcher entries = ENTRY.matcher(source);
    int start = -1;
    String key = null;
    while (true) {
      boolean found = entries.find();
      if (key != null) {
        String block = source.substring(start, found ? entries.start() : source.length());
        if (!key.startsWith("/") && !key.equals(SearchLibraries.MY_INSTITUTION)) {
          rules.put(key, rules(key, block));
        }
      }
      if (!found) {
        return rules;
      }
      key = entries.group(1);
      start = entries.end();
    }
  }

  private static SearchLibraries.Rules rules(String key, String block) {
    String query = block.substring(0, block.indexOf("icon:"));
    if (query.contains("query: null")) {
      return new SearchLibraries.Rules(Set.of(), Set.of(), Set.of(), false, true);
    }
    Set<String> studyTags = new HashSet<>();
    Set<String> datasetTags = new HashSet<>();
    int termLists = 0;
    Matcher lists = TAG_LIST.matcher(query);
    while (lists.find()) {
      if (lists.group(1) != null) {
        studyTags.addAll(texts(lists.group(1)));
      } else {
        termLists++;
        (lists.group(2) != null ? studyTags : datasetTags)
            .addAll(texts(lists.group(2) != null ? lists.group(2) : lists.group(3)));
      }
    }
    Set<String> names = new HashSet<>();
    int phrases = 0;
    Matcher institutions = INSTITUTION.matcher(query);
    while (institutions.find()) {
      names.add(unescape(institutions.group(1)));
      phrases++;
    }
    boolean openAccess = OPEN_ACCESS.matcher(query).find();
    // Each clause of the query must be one that the rules above read.
    String shape = "The query of library " + key + " has a clause that this test does not read";
    assertTrue(
        !studyTags.isEmpty() || !datasetTags.isEmpty() || !names.isEmpty() || openAccess, shape);
    assertEquals(termLists, count(query, "terms:"), shape);
    assertEquals(phrases, count(query, "match_phrase:"), shape);
    assertEquals(openAccess ? 1 : 0, count(query, "term:"), shape);
    assertEquals(
        0,
        CLAUSE.matcher(query.replaceAll("terms:|match_phrase:|term:", "")).results().count(),
        shape);
    return new SearchLibraries.Rules(
        Set.copyOf(studyTags), Set.copyOf(datasetTags), Set.copyOf(names), openAccess, false);
  }

  private static final Pattern CLAUSE =
      Pattern.compile("\\b(range|exists|match|prefix|wildcard|regexp|must|must_not|filter)\\b");

  private static long count(String text, String token) {
    return Pattern.compile(Pattern.quote(token)).matcher(text).results().count();
  }

  private static Set<String> texts(String list) {
    Set<String> texts = new HashSet<>();
    Matcher matcher = TEXT.matcher(list);
    while (matcher.find()) {
      texts.add(unescape(matcher.group(1)));
    }
    return texts;
  }

  private static String unescape(String text) {
    return text.replaceAll("\\\\(.)", "$1");
  }
}
