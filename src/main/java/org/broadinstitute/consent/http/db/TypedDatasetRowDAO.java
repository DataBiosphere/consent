package org.broadinstitute.consent.http.db;

import java.util.List;
import java.util.Map;
import org.jdbi.v3.sqlobject.config.KeyColumn;
import org.jdbi.v3.sqlobject.config.ValueColumn;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * The rows of the {@code datasets} view: one sorted page of datasets that already passed the rules
 * and the filters of a request, and their search documents.
 */
public interface TypedDatasetRowDAO {

  /**
   * One page of the datasets, sorted by the key (typed search contract, section 5). Text compares
   * by bytes, with regard to case. A row without a value, or one that {@code sortReaders} leaves
   * out, comes last in both orders. The dataset id, ascending, breaks each tie, so pages never
   * repeat or skip a row.
   *
   * <p>The text keys read the live name of the dataset, its study and its DAC, as the filters do.
   *
   * @param sortKey The key of the sort, or null for dataset id order
   * @param sortReaders The datasets whose row class reads the sort key
   */
  @SqlQuery(
      """
      SELECT sd.dataset_id
      FROM dataset_search_document sd
      JOIN dataset d ON d.dataset_id = sd.dataset_id
      LEFT JOIN study s ON s.study_id = d.study_id
      LEFT JOIN dac ON dac.dac_id = d.dac_id AND dac.deleted IS NOT TRUE
      CROSS JOIN LATERAL (
          SELECT (sd.dataset_id IN (SELECT unnest(CAST(:sortReaders AS int[])))) IS TRUE AS reads
      ) reader
      CROSS JOIN LATERAL (
          SELECT
              CASE WHEN reader.reads THEN
                  NULLIF(CASE :sortKey
                      WHEN 'datasetName' THEN d.name
                      WHEN 'datasetIdentifier' THEN
                          'DUOS-' || lpad(CAST(d.alias AS bigint)::text,
                                          greatest(6, length(CAST(d.alias AS bigint)::text)), '0')
                      WHEN 'studyName' THEN s.name
                      WHEN 'accessManagement' THEN sd.access_management
                      WHEN 'dac' THEN dac.name
                  END, '')
              END AS text_value,
              CASE WHEN reader.reads AND :sortKey = 'participantCount'
                   THEN sd.participant_count
              END AS number_value
      ) sort
      WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
      ORDER BY
          CASE WHEN NOT :descending THEN sort.text_value END COLLATE "C" ASC NULLS LAST,
          CASE WHEN :descending THEN sort.text_value END COLLATE "C" DESC NULLS LAST,
          CASE WHEN NOT :descending THEN sort.number_value END ASC NULLS LAST,
          CASE WHEN :descending THEN sort.number_value END DESC NULLS LAST,
          sd.dataset_id
      OFFSET :offset
      LIMIT :limit
      """)
  List<Integer> findPage(
      @Bind("datasetIds") List<Integer> datasetIds,
      @Bind("sortKey") String sortKey,
      @Bind("descending") boolean descending,
      @Bind("sortReaders") List<Integer> sortReaders,
      @Bind("offset") long offset,
      @Bind("limit") int limit);

  /**
   * The search document of each dataset, by id, without the study assets, which no dataset
   * projection returns. A document can name a study or DAC that the dataset has left; it then has
   * no fields of that study or DAC.
   */
  @SqlQuery(
      """
      SELECT sd.dataset_id,
             (CASE WHEN (sd.document #> '{study,studyId}' = to_jsonb(d.study_id)) IS TRUE
                   THEN sd.document #- '{study,assets}'
                   ELSE sd.document - 'study'
              END
              - CASE WHEN coalesce(sd.document -> 'dacId', sd.document #> '{dac,dacId}')
                          IS NOT DISTINCT FROM to_jsonb(d.dac_id)
                     THEN ARRAY[]::text[]
                     ELSE ARRAY['dac', 'dacId', 'dacApproval', 'soApprovalModel', 'instantApprovalEligible']
                END)::text AS document
      FROM dataset_search_document sd
      JOIN dataset d ON d.dataset_id = sd.dataset_id
      WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
      """)
  @KeyColumn("dataset_id")
  @ValueColumn("document")
  Map<Integer, String> findDocuments(@Bind("datasetIds") List<Integer> datasetIds);
}
