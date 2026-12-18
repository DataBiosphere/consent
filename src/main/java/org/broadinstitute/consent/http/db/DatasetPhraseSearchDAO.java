package org.broadinstitute.consent.http.db;

import java.util.List;
import org.broadinstitute.consent.http.service.search.DatasetRowClass;
import org.broadinstitute.consent.http.service.search.SearchTextField;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/** Matches search text within one value of a field the server allows a caller to search. */
public interface DatasetPhraseSearchDAO {

  /**
   * A group of datasets already checked for live visibility and classified for the caller and
   * projection. The server supplies the class and IDs. The request supplies only the text. Resolve
   * visibility and the row class in the same database snapshot as the match.
   *
   * @param minPrefixLength The characters the last word needs to match as a prefix; a shorter last
   *     word matches only a whole word
   */
  record PhraseSearch(
      List<Integer> visibleDatasetIds, DatasetRowClass rowClass, String text, int minPrefixLength) {

    public PhraseSearch {
      // PostgreSQL text cannot hold NUL. Treat it as a word boundary like other punctuation.
      text = text == null ? null : text.replace('\0', ' ');
    }

    public List<String> fieldPaths() {
      return rowClass.searchFields().stream().map(SearchTextField::path).sorted().toList();
    }
  }

  /**
   * The matching IDs from this visibility and row-class group, in ID order. A phrase cannot cross
   * fields, array values, or asset entries. A query without searchable text, or with a word too
   * long for PostgreSQL to index, matches no IDs. Only the start of a very long field value is
   * searched.
   *
   * <p>It reads the text that was indexed with the search row. The text of the study fields is
   * stored once for the study, so a match on it gives each visible dataset of the study.
   *
   * <p>The visible IDs are intersected with the matches, not joined to the text. PostgreSQL reuses
   * one plan after some calls and does not know how many IDs a call has, so with a join it chose a
   * plan that was about ten times slower for a long list.
   */
  @SqlQuery(
      """
      WITH query AS MATERIALIZED (
        SELECT dataset_phrase_query(:text, :minPrefixLength) AS phrase
      )
      (
        SELECT t.dataset_id
        FROM query
        JOIN dataset_search_text t ON t.search_vector @@ query.phrase
        WHERE t.field_path = ANY(CAST(:fieldPaths AS text[]))
        UNION
        SELECT d.dataset_id
        FROM (
          SELECT DISTINCT t.study_id
          FROM query
          JOIN study_search_text t ON t.search_vector @@ query.phrase
          WHERE t.field_path = ANY(CAST(:fieldPaths AS text[]))
        ) AS matched
        JOIN dataset d ON d.study_id = matched.study_id
        JOIN dataset_search_document sd ON sd.dataset_id = d.dataset_id
      )
      INTERSECT
      SELECT unnest(CAST(:visibleDatasetIds AS int[]))
      ORDER BY dataset_id
      """)
  List<Integer> findMatchingDatasetIds(@BindMethods PhraseSearch search);
}
