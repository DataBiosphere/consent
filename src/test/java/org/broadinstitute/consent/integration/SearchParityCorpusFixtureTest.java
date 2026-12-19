package org.broadinstitute.consent.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DacRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.DatasetRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.StudyRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpus.UserRow;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusCore;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.NotBound;
import org.broadinstitute.consent.http.service.search.parity.ParityBindings;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog.Pair;
import org.junit.jupiter.api.Test;

/**
 * Checks the fixture of {@link SearchParityReplayCorpusTest} against the pair catalog and the
 * corpus. It needs no database and no Elasticsearch, so it has no {@code elasticsearch} tag and
 * runs in every CI build: a catalog or fixture change that drifts apart fails here.
 */
class SearchParityCorpusFixtureTest {

  private static final SearchCorpus CORPUS = SearchCorpusCore.build();

  @Test
  void everyCatalogValueHasACorpusKey() throws IOException {
    SearchParityCorpusFixture fixture = SearchParityCorpusFixture.read();
    // A distinct stand-in value for each corpus key, so that no database is needed.
    Map<Object, Integer> standIns = new HashMap<>();
    Function<Object, Integer> standIn = key -> standIns.computeIfAbsent(key, k -> standIns.size());
    ParityBindings bindings =
        fixture.bindings(
            standIn::apply,
            key -> "stand-in-" + standIn.apply(key),
            standIn::apply,
            standIn::apply,
            standIn::apply,
            alias -> "stand-in-" + alias,
            standIn::apply);

    List<String> notBound = new ArrayList<>();
    for (Pair pair : SearchPairCatalog.pairs()) {
      if (ParityBindings.apply(pair, bindings) instanceof NotBound missing) {
        notBound.add(pair + ": " + missing.missing());
      }
    }
    assertEquals(List.of(), notBound);

    Set<String> users = CORPUS.users().stream().map(UserRow::key).collect(Collectors.toSet());
    Set<String> dacs = CORPUS.dacs().stream().map(DacRow::key).collect(Collectors.toSet());
    Set<String> studies = CORPUS.studies().stream().map(StudyRow::key).collect(Collectors.toSet());
    Set<Integer> aliases =
        CORPUS.datasets().stream().map(DatasetRow::alias).collect(Collectors.toSet());
    assertTrue(users.containsAll(fixture.userIds().values()), "user keys");
    assertTrue(users.containsAll(fixture.emails().values()), "email user keys");
    assertTrue(dacs.containsAll(fixture.dacIds().values()), "DAC keys");
    assertTrue(studies.containsAll(fixture.studyIds().values()), "study keys");
    assertTrue(aliases.containsAll(fixture.datasetIds().values()), "dataset aliases");
    assertTrue(aliases.containsAll(fixture.datasetIdentifiers().values()), "identifier aliases");
    assertEquals(1, fixture.institutionIds().size(), "the corpus has one institution");
    assertEquals(
        Set.of(SearchParityCorpusFixture.institutionName(CORPUS)),
        Set.copyOf(fixture.institutionIds().values()),
        "the institution key is the name of the corpus's one institution");
  }
}
