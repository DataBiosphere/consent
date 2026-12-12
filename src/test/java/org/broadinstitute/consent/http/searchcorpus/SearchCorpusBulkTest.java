package org.broadinstitute.consent.http.searchcorpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.Publication;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.StudyRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusBulk.Parameters;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusBulk.Preset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.aggregator.ArgumentsAccessor;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The bulk of each preset has its sizes and stays apart from the core. SearchCorpusCoreTest checks
 * the rules of each row on the corpus of each preset.
 */
class SearchCorpusBulkTest {

  /**
   * The counts of the whole corpus of each preset, the core included. A change to the generator or
   * the core changes this table, so the change shows in the diff.
   */
  @ParameterizedTest
  @CsvSource(
      textBlock =
          """
          # preset,   users, DACs, studies, public, datasets, controlled, published, largest DAC,
          #           second-largest DAC, largest study (datasets)
          SMALL,        109,   13,      23,     16,      218,        170,       199,    80,   41,  45
          LARGE,        427,   53,    2003,   1600,    10018,       7942,      9325,  2000, 1116, 176
          EXTRA_LARGE, 1377,  103,   10003,   8002,    50018,      40050,     46529, 10000, 3920, 392
          """)
  void eachPresetHasItsSummary(ArgumentsAccessor row) {
    SearchCorpus corpus = SearchCorpusBulk.corpus(row.get(0, Preset.class));
    List<Long> expected = IntStream.range(1, row.size()).mapToObj(row::getLong).toList();

    assertEquals(
        expected,
        List.of(
            (long) corpus.users().size(),
            (long) corpus.dacs().size(),
            (long) corpus.studies().size(),
            corpus.studies().stream().filter(StudyRow::publicVisibility).count(),
            (long) corpus.datasets().size(),
            corpus.datasets().stream()
                .filter(d -> "controlled".equals(d.accessManagement()))
                .count(),
            corpus.datasets().stream()
                .filter(d -> d.publication() == Publication.PUBLISHED)
                .count(),
            sizes(corpus, DatasetRow::dacKey).get(0),
            sizes(corpus, DatasetRow::dacKey).get(1),
            sizes(corpus, DatasetRow::studyKey).get(0)));
  }

  /** The largest DAC has its size, and no other DAC ties it, so one DAC is the widest scope. */
  @ParameterizedTest
  @EnumSource(Preset.class)
  void theLargestDacIsAlone(Preset preset) {
    List<Long> sizes = sizes(SearchCorpusBulk.generate(preset.parameters()), DatasetRow::dacKey);

    assertEquals(preset.parameters().largestDac(), sizes.get(0));
    assertTrue(sizes.get(1) < sizes.get(0));
  }

  @ParameterizedTest
  @EnumSource(Preset.class)
  void bulkKeysAndAliasesStayApartFromTheCore(Preset preset) {
    SearchCorpus bulk = SearchCorpusBulk.generate(preset.parameters());
    List<DatasetRow> core = SearchCorpusCore.build().datasets();

    assertTrue(core.stream().allMatch(d -> d.alias() < SearchCorpusBulk.FIRST_ALIAS));
    assertTrue(bulk.datasets().stream().allMatch(d -> d.alias() >= SearchCorpusBulk.FIRST_ALIAS));
    Stream.of(
            bulk.users().stream().map(SearchCorpus.UserRow::key),
            bulk.dacs().stream().map(SearchCorpus.DacRow::key),
            bulk.studies().stream().map(StudyRow::key))
        .flatMap(Function.identity())
        .forEach(key -> assertTrue(key.startsWith(SearchCorpusBulk.KEY_PREFIX), key));
  }

  /** The other DACs must fit below the largest, else the generator could not stop. */
  @Test
  void parametersRejectAnImpossibleLargestDac() {
    assertThrows(IllegalArgumentException.class, () -> new Parameters(10, 100, 3, 20));
    assertThrows(IllegalArgumentException.class, () -> new Parameters(10, 5, 3, 5));
    // A negative size would overflow the capacity check.
    assertThrows(IllegalArgumentException.class, () -> new Parameters(1, 1, 2, Integer.MIN_VALUE));
    // The last alias would pass Integer.MAX_VALUE.
    assertThrows(
        IllegalArgumentException.class,
        () -> new Parameters(1, Integer.MAX_VALUE, 2, Integer.MAX_VALUE));
  }

  /**
   * The datasets of each publication value, the core included, in the order of {@link
   * Publication#values()}, so a change to how the bulk spreads them shows in the diff.
   */
  @ParameterizedTest
  @CsvSource({
    "SMALL, 199 12 1 1 2 1 1 1",
    "LARGE, 9325 616 14 11 12 16 13 11",
    "EXTRA_LARGE, 46529 3130 75 60 53 53 62 56"
  })
  void eachPresetHasItsPublications(Preset preset, String counts) {
    SearchCorpus corpus = SearchCorpusBulk.corpus(preset);

    assertEquals(
        counts,
        Arrays.stream(Publication.values())
            .map(
                p ->
                    String.valueOf(
                        corpus.datasets().stream().filter(d -> d.publication() == p).count()))
            .collect(Collectors.joining(" ")));
  }

  /** The dataset counts of the DACs or studies, the largest first. */
  private static List<Long> sizes(SearchCorpus corpus, Function<DatasetRow, String> group) {
    return corpus.datasets().stream()
        .filter(d -> group.apply(d) != null)
        .collect(Collectors.groupingBy(group, Collectors.counting()))
        .values()
        .stream()
        .sorted(Comparator.reverseOrder())
        .toList();
  }
}
