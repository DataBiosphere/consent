package org.broadinstitute.consent.http.db;

import java.util.List;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * The study rows of the {@code studies} view: the visible datasets that match the typed filters,
 * grouped by their study (docs/plans/typed-search-studies.md, sections 1 and 5). A study with no
 * matching dataset is not a row, and a dataset without a study is in no row. The page and the total
 * repeat one {@code matching} CTE, so a total counts the rows that the pages return.
 *
 * <p>The study is that of the live dataset, which the visibility rules read.
 */
public interface TypedStudyDAO {

  /**
   * One study row. The counts and the ids cover the matching datasets only.
   *
   * @param datasetIds The matching datasets, in id order: 10,000 at most
   */
  record StudyRow(
      int studyId, int datasetCount, long totalParticipants, List<Integer> datasetIds) {}

  /** One page of the study rows, in study id order. */
  @RegisterConstructorMapper(StudyRow.class)
  @SqlQuery(
      """
      WITH matching AS (
          SELECT sd.dataset_id, d.study_id, sd.participant_count
          FROM dataset_search_document sd
          JOIN dataset d ON d.dataset_id = sd.dataset_id
          LEFT JOIN dac ON dac.dac_id = d.dac_id AND dac.deleted IS NOT TRUE
          WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
            AND d.study_id IS NOT NULL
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
      study_row AS (
          SELECT m.study_id,
                 count(*) AS dataset_count,
                 COALESCE(sum(m.participant_count), 0) AS total_participants,
                 array_agg(m.dataset_id ORDER BY m.dataset_id) AS matching_ids
          FROM matching m
          GROUP BY m.study_id
      ),
      page AS (
          SELECT r.study_id, r.dataset_count, r.total_participants, r.matching_ids
          FROM study_row r
          ORDER BY r.study_id
          OFFSET :offset
          LIMIT :limit
      )
      SELECT p.study_id,
             p.dataset_count,
             p.total_participants,
             p.matching_ids[1 : 10000] AS dataset_ids
      FROM page p
      ORDER BY p.study_id
      """)
  List<StudyRow> findStudyRows(
      @BindMethods TypedDatasetFilterQuery query,
      @Bind("offset") long offset,
      @Bind("limit") int limit);

  /** The number of study rows, without a page. */
  @SqlQuery(
      """
      WITH matching AS (
          SELECT sd.dataset_id, d.study_id, sd.participant_count
          FROM dataset_search_document sd
          JOIN dataset d ON d.dataset_id = sd.dataset_id
          LEFT JOIN dac ON dac.dac_id = d.dac_id AND dac.deleted IS NOT TRUE
          WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
            AND d.study_id IS NOT NULL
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
      )
      SELECT count(DISTINCT m.study_id)
      FROM matching m
      """)
  long countStudies(@BindMethods TypedDatasetFilterQuery query);
}
