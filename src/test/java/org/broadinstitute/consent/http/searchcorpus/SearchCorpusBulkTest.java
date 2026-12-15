package org.broadinstitute.consent.http.searchcorpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.models.AssetDataUse;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetKind;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.AssetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DarRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DarState;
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
          SMALL,        120,   13,      23,     16,      218,        170,       199,    80,   41,  45
          LARGE,       1428,   53,    2003,   1600,    10018,       7942,      9325,  2000, 1116, 176
          EXTRA_LARGE, 6378,  103,   10003,   8002,    50018,      40050,     46529, 10000, 3920, 392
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

  /**
   * The original DARs of the whole corpus of each preset in each state, the core included: the core
   * has one of each. Pinned as the summary above is.
   */
  @ParameterizedTest
  @CsvSource(
      textBlock =
          """
          # preset,   draft, submitted, approved, denied, canceled, closed out, expired
          SMALL,          4,        11,       18,      3,        4,          5,       2
          LARGE,        429,       555,     1653,    356,      226,        404,     384
          EXTRA_LARGE, 1959,      3018,     7988,   1969,     1045,       1978,    2050
          """)
  void eachPresetHasItsDarStates(ArgumentsAccessor row) {
    Map<DarState, Long> states =
        SearchCorpusBulk.corpus(row.get(0, Preset.class)).darStates().values().stream()
            .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()));

    assertEquals(
        IntStream.range(1, row.size()).mapToObj(row::getLong).toList(),
        Arrays.stream(DarState.values()).map(s -> states.getOrDefault(s, 0L)).toList());
  }

  /**
   * The original bulk DARs that name a dataset of a private study, pinned: about one in ten of the
   * DARs that are not drafts. SearchCorpusCoreTest lets a submitted bulk DAR name such a dataset,
   * so this count is what shows a generator that names them more often.
   */
  @ParameterizedTest
  @CsvSource({"SMALL, 2", "LARGE, 354", "EXTRA_LARGE, 1734"})
  void eachPresetHasItsDarsOnHiddenStudies(Preset preset, long count) {
    SearchCorpus bulk = SearchCorpusBulk.generate(preset.parameters());
    Set<String> hidden =
        bulk.studies().stream()
            .filter(s -> !s.publicVisibility())
            .map(StudyRow::key)
            .collect(Collectors.toSet());
    Set<Integer> onHiddenStudies =
        bulk.datasets().stream()
            .filter(d -> hidden.contains(d.studyKey()))
            .map(DatasetRow::alias)
            .collect(Collectors.toSet());

    assertEquals(
        count,
        bulk.dars().stream()
            .filter(d -> d.parentKey() == null)
            .filter(d -> d.datasetAliases().stream().anyMatch(onHiddenStudies::contains))
            .count());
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
    assertTrue(
        bulk.dars().stream()
            .flatMap(d -> d.datasetAliases().stream())
            .allMatch(a -> a >= SearchCorpusBulk.FIRST_ALIAS));
    Stream.of(
            bulk.users().stream().map(SearchCorpus.UserRow::key),
            bulk.dacs().stream().map(SearchCorpus.DacRow::key),
            bulk.studies().stream().map(StudyRow::key),
            bulk.dars().stream().map(DarRow::key),
            bulk.dars().stream().map(DarRow::researcherKey),
            bulk.dars().stream().map(DarRow::parentKey).filter(Objects::nonNull),
            bulk.dars().stream().map(DarRow::signingOfficialKey).filter(Objects::nonNull),
            bulk.assets().stream().map(AssetRow::key),
            bulk.assets().stream().map(AssetRow::studyKey))
        .flatMap(Function.identity())
        .forEach(key -> assertTrue(key.startsWith(SearchCorpusBulk.KEY_PREFIX), key));
  }

  /**
   * The assets of each preset. They are drawn last, so the counts of the other tests here hold with
   * them: adding them changed no other row.
   */
  @ParameterizedTest
  @CsvSource({"SMALL, 79", "LARGE, 5914", "EXTRA_LARGE, 30295"})
  void eachPresetHasItsAssets(Preset preset, int count) {
    assertEquals(count, SearchCorpusBulk.generate(preset.parameters()).assets().size());
  }

  /**
   * Each kind has bulk assets, and each filtered field, and the data use of a model or workspace,
   * has two values or more and is absent from some asset, so a filter keeps some assets and drops
   * others. A list field holds a list. The small preset has too few assets of a kind for that; the
   * core holds those cases. SearchCorpusCoreTest checks each preset's data use is valid.
   */
  @ParameterizedTest
  @EnumSource(value = Preset.class, names = "SMALL", mode = EnumSource.Mode.EXCLUDE)
  void bulkAssetsVary(Preset preset) {
    List<AssetRow> assets = SearchCorpusBulk.generate(preset.parameters()).assets();
    for (AssetKind kind : AssetKind.values()) {
      List<JsonObject> entries =
          assets.stream()
              .filter(a -> a.kind() == kind)
              .map(a -> JsonParser.parseString(a.entry()).getAsJsonObject())
              .toList();
      assertFalse(entries.isEmpty(), kind.name());
      List<String> fields = new ArrayList<>(kind.filteredFields());
      if (kind.hasDataUse()) {
        fields.add(AssetDataUse.DATA_USE);
      }
      for (String field : fields) {
        List<String> values = entries.stream().map(e -> value(e, field)).toList();
        if (Set.of("cloud", "tags", "tools").contains(field)) {
          assertTrue(values.stream().allMatch(v -> v == null || v.startsWith("[")), field);
        }
        assertTrue(values.stream().filter(Objects::nonNull).distinct().count() >= 2, field);
        assertTrue(values.contains(null), field);
      }
    }
  }

  /** The field at a dotted path, as text, or null where it is absent. */
  private static String value(JsonObject entry, String field) {
    JsonElement element = entry;
    for (String part : field.split("\\.")) {
      if (element == null || !element.isJsonObject()) {
        return null;
      }
      element = element.getAsJsonObject().get(part);
    }
    return element == null ? null : element.toString();
  }

  /**
   * Adding DARs changes no user, DAC, study or dataset: the generator draws them after those and
   * appends their users, so the bulk of slice 7, without DARs, is the start of each list. The
   * assets, drawn after the DARs, do change.
   */
  @ParameterizedTest
  @EnumSource(Preset.class)
  void darsChangeNoOtherRow(Preset preset) {
    Parameters with = preset.parameters();
    SearchCorpus bulk = SearchCorpusBulk.generate(with);
    SearchCorpus without =
        SearchCorpusBulk.generate(
            new Parameters(with.studies(), with.datasets(), with.dacs(), with.largestDac()));

    assertTrue(without.dars().isEmpty());
    assertEquals(without.users(), bulk.users().subList(0, without.users().size()));
    assertEquals(
        List.of(without.dacs(), without.studies(), without.datasets()),
        List.of(bulk.dacs(), bulk.studies(), bulk.datasets()));
    assertEquals(
        bulk.dars().stream().filter(d -> d.parentKey() == null).count(), (long) with.dars());
  }

  /**
   * The bulk has the cases that the core leaves to it: an approved DAR on a dataset of a study
   * hidden after the submission (the DAR grant of the typed search), and a DAR closed out inside
   * its term though submitted longer ago than the term, which is CLOSED_OUT, not EXPIRED.
   */
  @ParameterizedTest
  @EnumSource(Preset.class)
  void theBulkHasHiddenAndOldClosedOutDars(Preset preset) {
    SearchCorpus bulk = SearchCorpusBulk.generate(preset.parameters());
    Map<String, DarState> states = bulk.darStates();
    Map<Integer, String> studyOf =
        bulk.datasets().stream()
            .filter(d -> d.studyKey() != null)
            .collect(Collectors.toMap(DatasetRow::alias, DatasetRow::studyKey));
    Set<String> hidden =
        bulk.studies().stream()
            .filter(s -> !s.publicVisibility())
            .map(StudyRow::key)
            .collect(Collectors.toSet());

    assertTrue(
        bulk.dars().stream()
            .filter(d -> states.get(d.key()) == DarState.APPROVED)
            .anyMatch(
                d -> d.datasetAliases().stream().anyMatch(a -> hidden.contains(studyOf.get(a)))));
    assertTrue(
        bulk.dars().stream()
            .filter(d -> states.get(d.key()) == DarState.CLOSED_OUT)
            .anyMatch(d -> d.submittedDaysAgo() >= SearchCorpus.TERM_DAYS));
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
    assertThrows(IllegalArgumentException.class, () -> new Parameters(10, 100, 3, 50, -1));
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
