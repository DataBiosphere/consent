package org.broadinstitute.consent.http.service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.db.DatasetPhraseSearchDAO;
import org.broadinstitute.consent.http.db.DatasetPhraseSearchDAO.PhraseSearch;
import org.broadinstitute.consent.http.service.TypedSearchQueries.QueryBudget;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.jdbi.v3.core.Jdbi;

/**
 * Applies the {@code search} text of a typed search request (typed search contract, section 2):
 * each visible dataset is matched only on the search fields of its row class.
 */
public class TypedSearchTextService {

  private final DatasetPhraseSearchDAO datasetPhraseSearchDAO;
  private final Duration textMatchTimeout;
  private final int minPrefixLength;

  public TypedSearchTextService(Jdbi jdbi, TypedSearchConfiguration configuration) {
    this.datasetPhraseSearchDAO = jdbi.onDemand(DatasetPhraseSearchDAO.class);
    this.textMatchTimeout = configuration.textMatchTimeout();
    this.minPrefixLength = configuration.minPrefixLength();
  }

  /**
   * Run it with {@link TypedSearchQueries#run}, in the snapshot that resolved the row classes.
   *
   * @param rowClasses The visible datasets, each with its row class
   * @param text The search text; null or empty matches each dataset
   * @param queries The budget of the request; each text match also stops at its own time limit
   * @return The matching datasets, in id order
   */
  public List<Integer> findMatchingDatasetIds(
      Map<Integer, DatasetRowClass> rowClasses, String text, QueryBudget queries) {
    if (text == null || text.isEmpty()) {
      return rowClasses.keySet().stream().sorted().toList();
    }
    Map<DatasetRowClass, List<Integer>> byClass =
        rowClasses.entrySet().stream()
            .collect(
                Collectors.groupingBy(
                    Map.Entry::getValue,
                    () -> new EnumMap<>(DatasetRowClass.class),
                    Collectors.mapping(Map.Entry::getKey, Collectors.toList())));
    List<Integer> matching = new ArrayList<>();
    for (Map.Entry<DatasetRowClass, List<Integer>> group : byClass.entrySet()) {
      queries.next(textMatchTimeout);
      matching.addAll(
          datasetPhraseSearchDAO.findMatchingDatasetIds(
              new PhraseSearch(group.getValue(), group.getKey(), text, minPrefixLength)));
    }
    return matching.stream().sorted().toList();
  }
}
