package org.broadinstitute.consent.http.db;

import java.util.List;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * The visible datasets that match the typed filters on the dataset keys. The page and the total
 * repeat one {@code WHERE} clause, so a total counts the rows that the pages return.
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
}
