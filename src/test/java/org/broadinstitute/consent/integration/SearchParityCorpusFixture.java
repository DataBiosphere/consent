package org.broadinstitute.consent.integration;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusLoader;
import org.broadinstitute.consent.http.service.search.parity.ParityBindings;

/**
 * The fixture of the corpus replay: for each kind of binding, each catalog value and its corpus
 * key.
 */
record SearchParityCorpusFixture(
    Map<String, String> userIds,
    Map<String, String> emails,
    Map<String, String> dacIds,
    Map<String, String> institutionIds,
    Map<String, Integer> datasetIds,
    Map<String, Integer> datasetIdentifiers,
    Map<String, String> studyIds) {

  static final String FIXTURE = "/fixtures/search-pairs-corpus.json";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  static SearchParityCorpusFixture read() throws IOException {
    try (InputStream in = SearchParityCorpusFixture.class.getResourceAsStream(FIXTURE)) {
      return MAPPER.readValue(in, SearchParityCorpusFixture.class);
    }
  }

  /** The bindings, with each corpus key replaced by the value that {@code value} gives it. */
  ParityBindings bindings(
      Function<String, Integer> userId,
      Function<String, String> email,
      Function<String, Integer> dacId,
      Function<String, Integer> institutionId,
      Function<Integer, Integer> datasetId,
      Function<Integer, String> identifier,
      Function<String, Integer> studyId) {
    return new ParityBindings(
        map(userIds, userId),
        map(emails, email),
        map(dacIds, dacId),
        map(institutionIds, institutionId),
        map(datasetIds, datasetId),
        map(datasetIdentifiers, identifier),
        map(studyIds, studyId));
  }

  private static <K, V> Map<String, V> map(Map<String, K> keys, Function<K, V> value) {
    Map<String, V> values = new HashMap<>();
    keys.forEach((catalogValue, corpusKey) -> values.put(catalogValue, value.apply(corpusKey)));
    return values;
  }

  /** The name of the one institution of the corpus, which the fixture names it by. */
  static String institutionName(SearchCorpus corpus) {
    return corpus.institutionName() != null
        ? corpus.institutionName()
        : SearchCorpusLoader.INSTITUTION_NAME;
  }
}
