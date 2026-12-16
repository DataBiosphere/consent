package org.broadinstitute.consent.http.db;

import java.util.List;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * The visible datasets that match the typed filters on the dataset keys. The page, the total and
 * the facets repeat one {@code WHERE} clause, so a total and the facets count the rows that the
 * pages return.
 *
 * <p>The filters read the typed columns of {@code dataset_search_document}, except {@code dac},
 * which matches the name that the DAC of the dataset has now. A dataset without a value matches no
 * filter on that key.
 */
public interface TypedDatasetFilterDAO {

  /** One page of the matching datasets, in id order. */
  @SqlQuery(
      """
      SELECT sd.dataset_id
      FROM dataset_search_document sd
      JOIN dataset d ON d.dataset_id = sd.dataset_id
      LEFT JOIN dac ON dac.dac_id = d.dac_id AND dac.deleted IS NOT TRUE
      WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
        AND (
            :accessManagementFilter = false
            OR sd.access_management = ANY(CAST(:accessManagement AS text[]))
        )
        AND NOT EXISTS (
            SELECT 1
            FROM jsonb_array_elements(CAST(:dataUse AS jsonb)) AS requested(codes)
            WHERE NOT COALESCE(
                sd.data_use_codes
                    && ARRAY(SELECT jsonb_array_elements_text(requested.codes)),
                false)
        )
        AND NOT EXISTS (
            SELECT 1
            FROM jsonb_array_elements(CAST(:dataUseModifiers AS jsonb)) AS requested(codes)
            WHERE NOT COALESCE(
                sd.data_use_modifier_codes
                    && ARRAY(SELECT jsonb_array_elements_text(requested.codes)),
                false)
        )
        AND NOT EXISTS (
            SELECT 1
            FROM jsonb_array_elements(CAST(:dataTypes AS jsonb)) AS requested(types)
            WHERE NOT COALESCE(
                sd.data_types
                    && ARRAY(SELECT jsonb_array_elements_text(requested.types)),
                false)
        )
        AND NOT EXISTS (
            SELECT 1
            FROM jsonb_array_elements(CAST(:dac AS jsonb)) AS requested(names)
            WHERE NOT COALESCE(
                lower(dac.name)
                    = ANY(ARRAY(SELECT lower(jsonb_array_elements_text(requested.names)))),
                false)
        )
        AND (
            CAST(:participantCountGte AS numeric) IS NULL
            OR sd.participant_count >= CAST(:participantCountGte AS numeric)
        )
        AND (
            CAST(:participantCountLte AS numeric) IS NULL
            OR sd.participant_count <= CAST(:participantCountLte AS numeric)
        )
        AND (
            :soApprovalModelFilter = false
            OR sd.so_approval_model = ANY(CAST(:soApprovalModel AS text[]))
        )
        AND (
            :instantApprovalFilter = false
            OR sd.instant_approval = ANY(CAST(:instantApproval AS boolean[]))
        )
      ORDER BY sd.dataset_id
      OFFSET :offset
      LIMIT :limit
      """)
  List<Integer> findMatchingDatasetIds(
      @BindMethods TypedDatasetFilterQuery query,
      @Bind("offset") long offset,
      @Bind("limit") int limit);

  /** The number of matching datasets, without a page. */
  @SqlQuery(
      """
      SELECT COUNT(*)
      FROM dataset_search_document sd
      JOIN dataset d ON d.dataset_id = sd.dataset_id
      LEFT JOIN dac ON dac.dac_id = d.dac_id AND dac.deleted IS NOT TRUE
      WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
        AND (
            :accessManagementFilter = false
            OR sd.access_management = ANY(CAST(:accessManagement AS text[]))
        )
        AND NOT EXISTS (
            SELECT 1
            FROM jsonb_array_elements(CAST(:dataUse AS jsonb)) AS requested(codes)
            WHERE NOT COALESCE(
                sd.data_use_codes
                    && ARRAY(SELECT jsonb_array_elements_text(requested.codes)),
                false)
        )
        AND NOT EXISTS (
            SELECT 1
            FROM jsonb_array_elements(CAST(:dataUseModifiers AS jsonb)) AS requested(codes)
            WHERE NOT COALESCE(
                sd.data_use_modifier_codes
                    && ARRAY(SELECT jsonb_array_elements_text(requested.codes)),
                false)
        )
        AND NOT EXISTS (
            SELECT 1
            FROM jsonb_array_elements(CAST(:dataTypes AS jsonb)) AS requested(types)
            WHERE NOT COALESCE(
                sd.data_types
                    && ARRAY(SELECT jsonb_array_elements_text(requested.types)),
                false)
        )
        AND NOT EXISTS (
            SELECT 1
            FROM jsonb_array_elements(CAST(:dac AS jsonb)) AS requested(names)
            WHERE NOT COALESCE(
                lower(dac.name)
                    = ANY(ARRAY(SELECT lower(jsonb_array_elements_text(requested.names)))),
                false)
        )
        AND (
            CAST(:participantCountGte AS numeric) IS NULL
            OR sd.participant_count >= CAST(:participantCountGte AS numeric)
        )
        AND (
            CAST(:participantCountLte AS numeric) IS NULL
            OR sd.participant_count <= CAST(:participantCountLte AS numeric)
        )
        AND (
            :soApprovalModelFilter = false
            OR sd.so_approval_model = ANY(CAST(:soApprovalModel AS text[]))
        )
        AND (
            :instantApprovalFilter = false
            OR sd.instant_approval = ANY(CAST(:instantApproval AS boolean[]))
        )
      """)
  long countMatchingDatasets(@BindMethods TypedDatasetFilterQuery query);

  /**
   * The buckets of the requested facets, by facet key, then by count descending and value in byte
   * order. A dataset counts once in each bucket of its values. A value keeps the case it was
   * written with, not the lower case that the filters compare; a {@code dac} value is the current
   * DAC name. An empty value is missing and gives no bucket.
   *
   * <p>{@code IS TRUE} keeps each reader check a hashed subplan, not a semi-join or an array scan.
   */
  @RegisterConstructorMapper(FacetBucket.class)
  @SqlQuery(
      """
      WITH matched AS (
          SELECT sd.dataset_id, sd.document, sd.access_management, dac.name AS dac_name
          FROM dataset_search_document sd
          JOIN dataset d ON d.dataset_id = sd.dataset_id
          LEFT JOIN dac ON dac.dac_id = d.dac_id AND dac.deleted IS NOT TRUE
          WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
            AND (
                :accessManagementFilter = false
                OR sd.access_management = ANY(CAST(:accessManagement AS text[]))
            )
            AND NOT EXISTS (
                SELECT 1
                FROM jsonb_array_elements(CAST(:dataUse AS jsonb)) AS requested(codes)
                WHERE NOT COALESCE(
                    sd.data_use_codes
                        && ARRAY(SELECT jsonb_array_elements_text(requested.codes)),
                    false)
            )
            AND NOT EXISTS (
                SELECT 1
                FROM jsonb_array_elements(CAST(:dataUseModifiers AS jsonb)) AS requested(codes)
                WHERE NOT COALESCE(
                    sd.data_use_modifier_codes
                        && ARRAY(SELECT jsonb_array_elements_text(requested.codes)),
                    false)
            )
            AND NOT EXISTS (
                SELECT 1
                FROM jsonb_array_elements(CAST(:dataTypes AS jsonb)) AS requested(types)
                WHERE NOT COALESCE(
                    sd.data_types
                        && ARRAY(SELECT jsonb_array_elements_text(requested.types)),
                    false)
            )
            AND NOT EXISTS (
                SELECT 1
                FROM jsonb_array_elements(CAST(:dac AS jsonb)) AS requested(names)
                WHERE NOT COALESCE(
                    lower(dac.name)
                        = ANY(ARRAY(SELECT lower(jsonb_array_elements_text(requested.names)))),
                    false)
            )
            AND (
                CAST(:participantCountGte AS numeric) IS NULL
                OR sd.participant_count >= CAST(:participantCountGte AS numeric)
            )
            AND (
                CAST(:participantCountLte AS numeric) IS NULL
                OR sd.participant_count <= CAST(:participantCountLte AS numeric)
            )
            AND (
                :soApprovalModelFilter = false
                OR sd.so_approval_model = ANY(CAST(:soApprovalModel AS text[]))
            )
            AND (
                :instantApprovalFilter = false
                OR sd.instant_approval = ANY(CAST(:instantApproval AS boolean[]))
            )
      ),
      facet_values AS (
          SELECT 'accessManagement' AS facet_key, m.dataset_id, m.access_management AS value
          FROM matched m
          WHERE (m.dataset_id IN (SELECT unnest(CAST(:accessManagementDatasetIds AS int[])))) IS TRUE
          UNION ALL
          SELECT 'dataUse', m.dataset_id, code.value #>> '{}'
          FROM matched m
          CROSS JOIN LATERAL jsonb_path_query(m.document, '$.dataUse.primary[*].code') AS code(value)
          WHERE (m.dataset_id IN (SELECT unnest(CAST(:dataUseDatasetIds AS int[])))) IS TRUE
            AND jsonb_typeof(code.value) = 'string'
          UNION ALL
          SELECT 'dataUseModifiers', m.dataset_id, code.value #>> '{}'
          FROM matched m
          CROSS JOIN LATERAL jsonb_path_query(m.document, '$.dataUse.secondary[*].code') AS code(value)
          WHERE (m.dataset_id IN (SELECT unnest(CAST(:dataUseModifiersDatasetIds AS int[])))) IS TRUE
            AND jsonb_typeof(code.value) = 'string'
          UNION ALL
          SELECT 'dataType', m.dataset_id, data_type.value #>> '{}'
          FROM matched m
          CROSS JOIN LATERAL jsonb_path_query(m.document, '$.study.dataTypes[*]') AS data_type(value)
          WHERE (m.dataset_id IN (SELECT unnest(CAST(:dataTypeDatasetIds AS int[])))) IS TRUE
            AND jsonb_typeof(data_type.value) = 'string'
          UNION ALL
          SELECT 'dac', m.dataset_id, m.dac_name
          FROM matched m
          WHERE (m.dataset_id IN (SELECT unnest(CAST(:dacDatasetIds AS int[])))) IS TRUE
      ),
      buckets AS (
          SELECT facet_key, value, COUNT(DISTINCT dataset_id) AS count
          FROM facet_values
          WHERE value IS NOT NULL AND value <> ''
          GROUP BY facet_key, value
      ),
      ranked AS (
          SELECT facet_key, value, count,
              row_number() OVER (
                  PARTITION BY facet_key ORDER BY count DESC, value COLLATE "C") AS position
          FROM buckets
      )
      SELECT facet_key, value, count
      FROM ranked
      WHERE position <= CASE facet_key
          WHEN 'accessManagement' THEN :accessManagementSize
          WHEN 'dataUse' THEN :dataUseSize
          WHEN 'dataUseModifiers' THEN :dataUseModifiersSize
          WHEN 'dataType' THEN :dataTypeSize
          WHEN 'dac' THEN :dacSize
          END
      ORDER BY facet_key, position
      """)
  List<FacetBucket> countFacets(
      @BindMethods TypedDatasetFilterQuery query, @BindMethods TypedDatasetFacetQuery facets);

  /** One bucket of a facet, keyed by the name of its facet key. */
  record FacetBucket(String facetKey, String value, long count) {}
}
