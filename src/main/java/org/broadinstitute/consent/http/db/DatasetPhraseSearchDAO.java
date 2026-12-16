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
   */
  record PhraseSearch(List<Integer> visibleDatasetIds, DatasetRowClass rowClass, String text) {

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
   */
  @SqlQuery(
      """
      WITH query AS MATERIALIZED (
        SELECT dataset_phrase_prefix_query(:text) AS phrase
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
      """)
  List<Integer> findMatchingDatasetIds(@BindMethods PhraseSearch search);
}
