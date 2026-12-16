package org.broadinstitute.consent.http.db;

import java.util.List;
import org.broadinstitute.consent.http.service.search.StudySortKey;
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
 * <p>The study is that of the live dataset, which the visibility rules read. The fields of the
 * study come from the search document of the first matching dataset whose document is of that
 * study, and are empty without one. The dataset fields come from the document of each matching
 * dataset.
 */
public interface TypedStudyDAO {

  /**
   * One study row. The counts and lists cover the matching datasets only.
   *
   * @param dataUseCodes The distinct primary data use codes, by dataset count, then by code: 10 at
   *     most
   * @param accessTypes The distinct access management values, as the codes: 10 at most
   * @param datasetIds The matching datasets, in id order: 10,000 at most
   * @param modelCount The models of the study with a record id, whatever the asset filters
   * @param workspaceCount The workspaces of the study with a record id, as the models
   */
  record StudyRow(
      int studyId,
      String studyName,
      String studyDescription,
      String piName,
      String species,
      String phenotype,
      List<String> dataTypes,
      List<String> dataCustodianEmail,
      List<String> dataUseCodes,
      List<String> accessTypes,
      int datasetCount,
      long totalParticipants,
      List<Integer> datasetIds,
      int modelCount,
      int workspaceCount) {}

  /**
   * One page of the study rows, in the order of the sort key and then by study id. A row without a
   * value for the key comes last in both orders, and text compares by its bytes.
   *
   * @param sortKey The sort key, or null for study id order
   * @param descending Whether the key sorts in descending order. A list key sorts by its lowest
   *     value in ascending order and by its highest in descending order.
   */
  @RegisterConstructorMapper(StudyRow.class)
  @SqlQuery(
      """
      WITH matching AS (
          SELECT sd.dataset_id, d.study_id, sd.participant_count, sd.document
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
                 min(m.dataset_id) AS first_dataset_id,
                 array_agg(m.dataset_id ORDER BY m.dataset_id) AS matching_ids
          FROM matching m
          GROUP BY m.study_id
      ),
      sort_value AS (
          SELECT r.study_id, r.dataset_count, r.total_participants, r.matching_ids, r.first_dataset_id,
                 CASE CAST(:sortKey AS text)
                     WHEN 'STUDY_NAME' THEN
                         CASE WHEN jsonb_typeof(s.study -> 'studyName') = 'string'
                              THEN NULLIF(s.study ->> 'studyName', '') END
                     WHEN 'PHENOTYPE' THEN
                         CASE WHEN jsonb_typeof(s.study -> 'phenotype') = 'string'
                              THEN NULLIF(s.study ->> 'phenotype', '') END
                     WHEN 'SPECIES' THEN
                         CASE WHEN jsonb_typeof(s.study -> 'species') = 'string'
                              THEN NULLIF(s.study ->> 'species', '') END
                     WHEN 'PI_NAME' THEN
                         CASE WHEN jsonb_typeof(s.study -> 'piName') = 'string'
                              THEN NULLIF(s.study ->> 'piName', '') END
                     WHEN 'DATA_CUSTODIAN_EMAIL' THEN (
                         SELECT CASE WHEN :descending
                                     THEN max(element.value #>> '{}' COLLATE "C")
                                     ELSE min(element.value #>> '{}' COLLATE "C") END
                         FROM jsonb_array_elements(
                             CASE WHEN jsonb_typeof(s.study -> 'dataCustodianEmail') = 'array'
                                  THEN s.study -> 'dataCustodianEmail' ELSE '[]'::jsonb END
                         ) AS element(value)
                         WHERE jsonb_typeof(element.value) = 'string' AND element.value #>> '{}' <> ''
                     )
                 END AS sort_text,
                 CASE CAST(:sortKey AS text)
                     WHEN 'TOTAL_PARTICIPANTS' THEN r.total_participants
                     WHEN 'DATASET_COUNT' THEN r.dataset_count
                 END AS sort_number
          FROM study_row r
          -- A document keeps a former study until a refresh, so the study fields skip a document
          -- whose study is not the row's. OFFSET 0 reads each document once, not once per use.
          LEFT JOIN LATERAL (
              SELECT source.study
              FROM (
                  (
                      SELECT doc.study
                      FROM (
                          SELECT sd.document -> 'study' AS study
                          FROM dataset_search_document sd
                          WHERE sd.dataset_id = r.first_dataset_id
                          OFFSET 0
                      ) doc
                      WHERE doc.study -> 'studyId' = to_jsonb(r.study_id)
                  )
                  UNION ALL
                  (
                      SELECT doc.study
                      FROM (
                          SELECT sd.dataset_id, sd.document -> 'study' AS study
                          FROM dataset_search_document sd
                          WHERE sd.dataset_id = ANY(r.matching_ids)
                            AND sd.dataset_id > r.first_dataset_id
                          OFFSET 0
                      ) doc
                      WHERE doc.study -> 'studyId' = to_jsonb(r.study_id)
                      ORDER BY doc.dataset_id
                      LIMIT 1
                  )
              ) source
              WHERE CAST(:sortKey AS text)
                  IN ('STUDY_NAME', 'PHENOTYPE', 'SPECIES', 'PI_NAME', 'DATA_CUSTODIAN_EMAIL')
              LIMIT 1
          ) s ON true
      ),
      page AS (
          SELECT v.study_id, v.dataset_count, v.total_participants, v.matching_ids, v.first_dataset_id,
                 row_number() OVER (
                     ORDER BY (CASE WHEN NOT :descending THEN v.sort_text END) COLLATE "C" ASC NULLS LAST,
                              (CASE WHEN :descending THEN v.sort_text END) COLLATE "C" DESC NULLS LAST,
                              CASE WHEN NOT :descending THEN v.sort_number END ASC NULLS LAST,
                              CASE WHEN :descending THEN v.sort_number END DESC NULLS LAST,
                              v.study_id
                 ) AS position
          FROM sort_value v
          ORDER BY position
          OFFSET :offset
          LIMIT :limit
      )
      SELECT p.study_id,
             CASE WHEN jsonb_typeof(s.study -> 'studyName') = 'string'
                  THEN NULLIF(s.study ->> 'studyName', '') END AS study_name,
             CASE WHEN jsonb_typeof(s.study -> 'description') = 'string'
                  THEN NULLIF(s.study ->> 'description', '') END AS study_description,
             CASE WHEN jsonb_typeof(s.study -> 'piName') = 'string'
                  THEN NULLIF(s.study ->> 'piName', '') END AS pi_name,
             CASE WHEN jsonb_typeof(s.study -> 'species') = 'string'
                  THEN NULLIF(s.study ->> 'species', '') END AS species,
             CASE WHEN jsonb_typeof(s.study -> 'phenotype') = 'string'
                  THEN NULLIF(s.study ->> 'phenotype', '') END AS phenotype,
             ARRAY(
                 SELECT element.value #>> '{}'
                 FROM jsonb_array_elements(
                     CASE WHEN jsonb_typeof(s.study -> 'dataTypes') = 'array'
                          THEN s.study -> 'dataTypes' ELSE '[]'::jsonb END
                 ) WITH ORDINALITY AS element(value, ordinality)
                 WHERE jsonb_typeof(element.value) = 'string' AND element.value #>> '{}' <> ''
                 ORDER BY element.ordinality
             ) AS data_types,
             ARRAY(
                 SELECT element.value #>> '{}'
                 FROM jsonb_array_elements(
                     CASE WHEN jsonb_typeof(s.study -> 'dataCustodianEmail') = 'array'
                          THEN s.study -> 'dataCustodianEmail' ELSE '[]'::jsonb END
                 ) WITH ORDINALITY AS element(value, ordinality)
                 WHERE jsonb_typeof(element.value) = 'string' AND element.value #>> '{}' <> ''
                 ORDER BY element.ordinality
             ) AS data_custodian_email,
             ARRAY(
                 SELECT code.value
                 FROM dataset_search_document m
                 CROSS JOIN LATERAL (SELECT m.document #> '{dataUse,primary}' AS terms OFFSET 0) du
                 CROSS JOIN LATERAL (
                     SELECT DISTINCT term.value ->> 'code' AS value
                     FROM jsonb_array_elements(
                         CASE WHEN jsonb_typeof(du.terms) = 'array' THEN du.terms ELSE '[]'::jsonb END
                     ) AS term(value)
                     WHERE jsonb_typeof(term.value -> 'code') = 'string'
                       AND term.value ->> 'code' <> ''
                 ) code
                 WHERE m.dataset_id = ANY(p.matching_ids)
                 GROUP BY code.value
                 ORDER BY count(*) DESC, code.value COLLATE "C"
                 LIMIT 10
             ) AS data_use_codes,
             ARRAY(
                 SELECT access.value
                 FROM dataset_search_document m
                 CROSS JOIN LATERAL (SELECT m.document -> 'accessManagement' AS field OFFSET 0) am
                 CROSS JOIN LATERAL (
                     SELECT CASE WHEN jsonb_typeof(am.field) = 'string'
                                 THEN NULLIF(am.field #>> '{}', '') END AS value
                 ) access
                 WHERE m.dataset_id = ANY(p.matching_ids)
                   AND access.value IS NOT NULL
                 GROUP BY access.value
                 ORDER BY count(*) DESC, access.value COLLATE "C"
                 LIMIT 10
             ) AS access_types,
             p.dataset_count,
             p.total_participants,
             p.matching_ids[1 : 10000] AS dataset_ids,
             (
                 SELECT count(*)
                 FROM jsonb_array_elements(
                     CASE WHEN jsonb_typeof(s.study #> '{assets,models}') = 'array'
                          THEN s.study #> '{assets,models}' ELSE '[]'::jsonb END
                 ) AS asset(entry)
                 CROSS JOIN LATERAL (
                     SELECT CASE WHEN jsonb_typeof(asset.entry) = 'object'
                                      AND jsonb_typeof(asset.entry -> 'modelId') = 'number'
                                 THEN (asset.entry -> 'modelId')::numeric END AS number
                 ) id
                 WHERE id.number = trunc(id.number) AND id.number BETWEEN 1 AND 2147483647
             ) AS model_count,
             (
                 SELECT count(*)
                 FROM jsonb_array_elements(
                     CASE WHEN jsonb_typeof(s.study #> '{assets,workspaces}') = 'array'
                          THEN s.study #> '{assets,workspaces}' ELSE '[]'::jsonb END
                 ) AS asset(entry)
                 CROSS JOIN LATERAL (
                     SELECT CASE WHEN jsonb_typeof(asset.entry) = 'object'
                                      AND jsonb_typeof(asset.entry -> 'workspaceId') = 'number'
                                 THEN (asset.entry -> 'workspaceId')::numeric END AS number
                 ) id
                 WHERE id.number = trunc(id.number) AND id.number BETWEEN 1 AND 2147483647
             ) AS workspace_count
      FROM page p
      LEFT JOIN LATERAL (
          SELECT source.study
          FROM (
              (
                  SELECT doc.study
                  FROM (
                      SELECT sd.document -> 'study' AS study
                      FROM dataset_search_document sd
                      WHERE sd.dataset_id = p.first_dataset_id
                      OFFSET 0
                  ) doc
                  WHERE doc.study -> 'studyId' = to_jsonb(p.study_id)
              )
              UNION ALL
              (
                  SELECT doc.study
                  FROM (
                      SELECT sd.dataset_id, sd.document -> 'study' AS study
                      FROM dataset_search_document sd
                      WHERE sd.dataset_id = ANY(p.matching_ids)
                        AND sd.dataset_id > p.first_dataset_id
                      OFFSET 0
                  ) doc
                  WHERE doc.study -> 'studyId' = to_jsonb(p.study_id)
                  ORDER BY doc.dataset_id
                  LIMIT 1
              )
          ) source
          LIMIT 1
      ) s ON true
      ORDER BY p.position
      """)
  List<StudyRow> findStudyRows(
      @BindMethods TypedDatasetFilterQuery query,
      @Bind("sortKey") StudySortKey sortKey,
      @Bind("descending") boolean descending,
      @Bind("offset") long offset,
      @Bind("limit") int limit);

  /** The number of study rows, without a page. */
  @SqlQuery(
      """
      WITH matching AS (
          SELECT sd.dataset_id, d.study_id, sd.participant_count, sd.document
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
