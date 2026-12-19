package org.broadinstitute.consent.http.db;

import java.util.List;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * Read-only queries for the named rules of the search parity replay (design section 8.1). The
 * visibility grants are in {@link VisibleDatasetDAO}; these queries read only what it has no query
 * for.
 */
public interface ParityRuleDAO {

  /** The datasets whose study is not public, in id order. A dataset without a study is not one. */
  @SqlQuery(
      """
      SELECT d.dataset_id
      FROM dataset d
      JOIN study s ON s.study_id = d.study_id
      WHERE d.dataset_id = ANY(CAST(:datasetIds AS int[]))
        AND s.public_visibility IS NOT TRUE
      ORDER BY d.dataset_id
      """)
  List<Integer> findDatasetIdsOfNonPublicStudies(@Bind("datasetIds") List<Integer> datasetIds);

  /**
   * Of the datasets, those the user created or whose study the user created, in id order. The ES
   * ownership clause of My Data Submissions finds these by {@code createUserId} and {@code
   * study.dataSubmitterId}.
   */
  @SqlQuery(
      """
      SELECT d.dataset_id
      FROM dataset d
      LEFT JOIN study s ON s.study_id = d.study_id
      WHERE d.dataset_id = ANY(CAST(:datasetIds AS int[]))
        AND (d.create_user_id = :userId OR s.create_user_id = :userId)
      ORDER BY d.dataset_id
      """)
  List<Integer> findDatasetIdsCreatedBy(
      @Bind("userId") int userId, @Bind("datasetIds") List<Integer> datasetIds);

  /** Whether the study exists and is not public. */
  @SqlQuery(
      """
      SELECT EXISTS (
          SELECT 1 FROM study WHERE study_id = :studyId AND public_visibility IS NOT TRUE
      )
      """)
  boolean isStudyNonPublic(@Bind("studyId") int studyId);

  /** The published datasets of the studies. */
  @SqlQuery(
      """
      SELECT d.study_id, d.dataset_id
      FROM dataset d
      JOIN dataset_search_document sd ON sd.dataset_id = d.dataset_id
      WHERE d.study_id = ANY(CAST(:studyIds AS int[]))
      ORDER BY d.study_id, d.dataset_id
      """)
  @RegisterConstructorMapper(StudyDataset.class)
  List<StudyDataset> findPublishedDatasetsOfStudies(@Bind("studyIds") List<Integer> studyIds);

  record StudyDataset(int studyId, int datasetId) {}

  /**
   * The published datasets with a value of the key that holds one of the values as whole words
   * inside a longer value, and no value equal to one of them, without regard to case. The values
   * are the typed columns of {@code dataset_search_document}, and the current DAC name, as the
   * typed filters read them. A key other than {@code dataType}, {@code dataUse}, {@code
   * dataUseModifiers} or {@code dac} has no values.
   */
  @SqlQuery(
      """
      WITH dataset_value AS (
          SELECT sd.dataset_id,
                 lower(regexp_replace(v.value, '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g')) AS value
          FROM dataset_search_document sd
          JOIN dataset d ON d.dataset_id = sd.dataset_id
          LEFT JOIN dac ON dac.dac_id = d.dac_id AND dac.deleted IS NOT TRUE
          CROSS JOIN LATERAL unnest(
              CASE :key
                  WHEN 'dataType' THEN sd.data_types
                  WHEN 'dataUse' THEN sd.data_use_codes
                  WHEN 'dataUseModifiers' THEN sd.data_use_modifier_codes
                  WHEN 'dac' THEN ARRAY[CAST(dac.name AS text)]
              END
          ) AS v(value)
          WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
            AND v.value IS NOT NULL
      ),
      filter_value AS (
          SELECT lower(regexp_replace(f.value, '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g')) AS value,
                 ' ' || trim(regexp_replace(lower(f.value), '[^[:alnum:]]+', ' ', 'g')) || ' ' AS words
          FROM unnest(CAST(:values AS text[])) AS f(value)
      )
      SELECT DISTINCT dv.dataset_id
      FROM dataset_value dv
      JOIN filter_value fv
        ON fv.words <> '  '
       AND dv.value <> fv.value
       AND strpos(' ' || regexp_replace(dv.value, '[^[:alnum:]]+', ' ', 'g') || ' ', fv.words) > 0
      WHERE NOT EXISTS (
          SELECT 1
          FROM dataset_value w
          JOIN filter_value e ON e.value = w.value
          WHERE w.dataset_id = dv.dataset_id
      )
      ORDER BY dv.dataset_id
      """)
  List<Integer> findDatasetIdsMatchingOnlyAsWords(
      @Bind("key") String key,
      @Bind("values") List<String> values,
      @Bind("datasetIds") List<Integer> datasetIds);

  /**
   * The published datasets whose document has a study asset with a text value, at the list and path
   * of the condition, that holds one of its values as part of a longer value, and no such value
   * equal to one of them, without regard to case and after a trim of both values. A value that
   * holds the filter value as whole words does not count, and leaves the dataset out: the ES {@code
   * match_phrase} query of the pair matches it too ({@code MIT License} for {@code mit}). Only a
   * match inside a word, such as {@code submit}, is a match that ES misses.
   *
   * @param condition One condition of {@code AssetFilterConditions}, as a JSON array; its {@code
   *     list}, {@code path} and {@code values} are read
   */
  @SqlQuery(
      """
      WITH condition AS (
          SELECT c.value ->> 'list' AS list,
                 CAST(c.value ->> 'path' AS jsonpath) AS path,
                 ARRAY(SELECT lower(regexp_replace(v.value, '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g'))
                       FROM jsonb_array_elements_text(c.value -> 'values') AS v(value)) AS lower_values,
                 ARRAY(SELECT ' ' || trim(regexp_replace(lower(v.value), '[^[:alnum:]]+', ' ', 'g')) || ' '
                       FROM jsonb_array_elements_text(c.value -> 'values') AS v(value)) AS lower_words
          FROM jsonb_array_elements(CAST(:condition AS jsonb)) AS c(value)
      ),
      asset_value AS (
          SELECT sd.dataset_id,
                 lower(regexp_replace(field.value #>> '{}', '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g')) AS value,
                 c.lower_values,
                 c.lower_words
          FROM dataset_search_document sd
          CROSS JOIN condition c
          CROSS JOIN LATERAL jsonb_array_elements(
              CASE WHEN jsonb_typeof(sd.document #> ARRAY['study', 'assets', c.list]) = 'array'
                   THEN sd.document #> ARRAY['study', 'assets', c.list]
                   ELSE '[]'::jsonb END
          ) AS asset(entry)
          CROSS JOIN LATERAL jsonb_path_query(asset.entry, c.path, '{}', true) AS field(value)
          WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
            AND jsonb_typeof(asset.entry) = 'object'
            AND jsonb_typeof(field.value) = 'string'
      )
      SELECT DISTINCT a.dataset_id
      FROM asset_value a
      WHERE EXISTS (
          SELECT 1 FROM unnest(a.lower_values) AS lv(value)
          WHERE strpos(a.value, lv.value) > 0 AND a.value <> lv.value
      )
      AND NOT EXISTS (
          SELECT 1 FROM asset_value b
          WHERE b.dataset_id = a.dataset_id
            AND (b.value = ANY(b.lower_values)
                 OR EXISTS (
                     SELECT 1 FROM unnest(b.lower_words) AS lw(words)
                     WHERE lw.words <> '  '
                       AND strpos(' ' || regexp_replace(b.value, '[^[:alnum:]]+', ' ', 'g') || ' ',
                                  lw.words) > 0))
      )
      ORDER BY a.dataset_id
      """)
  List<Integer> findDatasetIdsWithPartialAssetValue(
      @Bind("condition") String condition, @Bind("datasetIds") List<Integer> datasetIds);
}
