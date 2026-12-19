package org.broadinstitute.consent.http.searchcorpus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DatasetPhraseSearchDAO;
import org.broadinstitute.consent.http.db.DatasetPhraseSearchDAO.PhraseSearch;
import org.broadinstitute.consent.http.searchcorpus.SearchCorpusLoader.LoadedCorpus;
import org.broadinstitute.consent.http.service.dao.DatasetPublication;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The search of the stored text gives the datasets that a scan of their documents gives. */
class PhraseSearchParityTest extends DAOTestHelper {

  private static final int MIN_PREFIX = new TypedSearchConfiguration().minPrefixLength();

  /** Reads each permitted value from the document itself, with no stored text. */
  private static final String DOCUMENT_SCAN =
      """
      WITH query AS MATERIALIZED (
        SELECT dataset_phrase_query(:text, :minPrefixLength) AS phrase
      )
      SELECT sd.dataset_id
      FROM dataset_search_document sd
      CROSS JOIN query
      WHERE sd.dataset_id = ANY(CAST(:visibleDatasetIds AS int[]))
        AND query.phrase IS NOT NULL
        AND EXISTS (
          SELECT 1
          FROM unnest(CAST(:fieldPaths AS text[])) AS paths(field_path)
          CROSS JOIN LATERAL jsonb_path_query(
              sd.document, CAST('$.' || paths.field_path || '[*]' AS jsonpath)
          ) AS field(value)
          WHERE jsonb_typeof(field.value) IN ('string', 'number')
            AND dataset_phrase_search_vector(field.value #>> '{}') @@ query.phrase
        )
      ORDER BY sd.dataset_id
      """;

  private List<Integer> datasetIds;
  private Integer lastDictionaryKey;

  @BeforeEach
  void loadAndPublish() {
    lastDictionaryKey = maxDictionaryKey();
    LoadedCorpus corpus =
        jdbi.withHandle(h -> SearchCorpusLoader.load(h, SearchCorpusCore.build()));
    datasetIds = corpus.datasetIds().values().stream().sorted().toList();
    Integer userId = corpus.userIds().values().iterator().next();
    // Some studies then have a dataset without a search row, which no search may find.
    List<Integer> published = datasetIds.stream().filter(id -> id % 3 != 0).toList();
    jdbi.useTransaction(h -> DatasetPublication.publish(h, userId, published));
  }

  /** The truncate before each DAO test keeps the dictionary, so remove the key a load adds. */
  @AfterEach
  void removeAddedDictionaryKeys() {
    executeSql("TRUNCATE dataset_property");
    executeSql("DELETE FROM dictionary WHERE key_id > " + lastDictionaryKey);
  }

  private static Integer maxDictionaryKey() {
    return jdbi.withHandle(
        h ->
            h.createQuery("SELECT COALESCE(MAX(key_id), 0) FROM dictionary")
                .mapTo(Integer.class)
                .one());
  }

  private static List<Integer> scan(PhraseSearch search) {
    return jdbi.withHandle(
        h -> h.createQuery(DOCUMENT_SCAN).bindMethods(search).mapTo(Integer.class).list());
  }

  private static List<Integer> search(PhraseSearch search) {
    return jdbi.withExtension(
        DatasetPhraseSearchDAO.class, dao -> dao.findMatchingDatasetIds(search));
  }

  /** The start of each text in a document, also of the fields that no caller may search. */
  private static List<String> terms() {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    """
                    SELECT DISTINCT left(value #>> '{}', 12) AS term
                    FROM dataset_search_document
                    CROSS JOIN LATERAL jsonb_path_query(document, 'strict $.**') AS value
                    WHERE jsonb_typeof(value) = 'string'
                    ORDER BY term
                    """)
                .mapTo(String.class)
                .list());
  }

  @Test
  void eachRowClassFindsWhatAScanOfTheDocumentsFinds() {
    // Every second dataset, so studies have hidden datasets too.
    List<Integer> visible = datasetIds.stream().filter(id -> id % 2 == 0).toList();
    List<String> terms = terms();
    assertTrue(terms.size() > 50, "terms: " + terms.size());

    for (DatasetRowClass rowClass : DatasetRowClass.values()) {
      boolean matched = false;
      for (String term : terms) {
        PhraseSearch search = new PhraseSearch(visible, rowClass, term, MIN_PREFIX);
        List<Integer> found = search(search);
        assertEquals(scan(search), found, rowClass + ": " + term);
        matched |= !found.isEmpty();
      }
      assertTrue(matched, rowClass + " matched no term");
    }
  }

  @Test
  void aLimitedRowDoesNotMatchOnAPersonalField() {
    String name = SearchCorpusLoader.PI_NAME;

    assertFalse(
        search(new PhraseSearch(datasetIds, DatasetRowClass.FULL, name, MIN_PREFIX)).isEmpty());
    assertEquals(
        List.of(),
        search(new PhraseSearch(datasetIds, DatasetRowClass.DAC_MEMBER_ONLY, name, MIN_PREFIX)));
    assertEquals(
        List.of(),
        search(new PhraseSearch(datasetIds, DatasetRowClass.SUBMITTED_DAR_ONLY, name, MIN_PREFIX)));
  }
}
