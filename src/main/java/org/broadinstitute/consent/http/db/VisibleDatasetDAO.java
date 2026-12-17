package org.broadinstitute.consent.http.db;

import java.util.List;
import java.util.Map;
import org.jdbi.v3.sqlobject.config.KeyColumn;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.config.ValueColumn;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * The published datasets a search may return. A row in {@code dataset_search_document} means
 * published; the rules read the live tables, so a change has effect when it commits.
 */
public interface VisibleDatasetDAO {

  /**
   * The published datasets that pass each rule switched on, in id order. Values are trimmed as
   * Java's {@code String.trim} does.
   */
  @SqlQuery(
      """
      SELECT d.dataset_id
      FROM dataset_search_document sd
      JOIN dataset d ON d.dataset_id = sd.dataset_id
      LEFT JOIN study s ON s.study_id = d.study_id
      LEFT JOIN users submitter ON submitter.user_id = d.create_user_id
      LEFT JOIN institution submitter_institution
          ON submitter_institution.institution_id = submitter.institution_id
      LEFT JOIN (
          SELECT DISTINCT ON (dp.dataset_id)
              dp.dataset_id,
              lower(regexp_replace(dp.property_value, '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g')) AS value
          FROM dataset_property dp
          WHERE (:approvedRule OR :libraryOpenAccess)
            AND lower(dp.schema_property) IN ('accessmanagement', 'consentgroup.accessmanagement')
            AND lower(regexp_replace(dp.property_value, '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g')) IN ('open', 'controlled', 'external')
          ORDER BY dp.dataset_id, lower(dp.schema_property) = 'accessmanagement' DESC, dp.property_id
      ) access_management ON access_management.dataset_id = d.dataset_id
      CROSS JOIN LATERAL (
          SELECT
              d.create_user_id = :userId AS dataset_creator,
              CASE WHEN :ownedByCaller
                        OR (:publicRule AND NOT :privileged AND s.public_visibility IS NOT TRUE)
                   THEN s.create_user_id = :userId
                        OR EXISTS (
                            SELECT 1
                            FROM study_property sp
                            CROSS JOIN LATERAL (
                                SELECT CASE WHEN pg_input_is_valid(sp.value, 'jsonb')
                                            THEN sp.value::jsonb END AS v
                            ) parsed
                            CROSS JOIN LATERAL jsonb_array_elements_text(
                                CASE WHEN jsonb_typeof(parsed.v) = 'array'
                                     THEN parsed.v ELSE '[]'::jsonb END
                            ) AS custodian(email)
                            WHERE sp.study_id = s.study_id
                              AND sp.key = 'dataCustodianEmail'
                              AND regexp_replace(custodian.email, '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g')
                                  = :email
                        )
              END AS study_owner
      ) caller
      WHERE (
          :publicRule = false
          OR s.study_id IS NULL
          OR s.public_visibility IS TRUE
          OR :privileged
          OR (:datasetCreatorGrant AND caller.dataset_creator IS TRUE)
          OR caller.study_owner IS TRUE
          OR (:memberGrant AND d.dac_id = ANY(CAST(:callerDacIds AS int[])))
          OR (:dacLibrary AND d.dac_id = ANY(CAST(:dacLibraryIds AS int[])))
          OR (
              :submittedDarGrant
              AND d.dataset_id IN (
                  SELECT dd.dataset_id
                  FROM data_access_request dar
                  JOIN dar_dataset dd ON dd.reference_id = dar.reference_id
                  WHERE :submittedDarGrant
                    AND dar.user_id = :userId
                    AND dar.submission_date IS NOT NULL
                    AND LOWER(dar.data->>'status') IS DISTINCT FROM 'canceled'
              )
          )
      )
      AND (
          :approvedRule = false
          OR access_management.value IS DISTINCT FROM 'controlled'
          OR d.dac_approval IS TRUE
      )
      AND (
          :ownedByCaller = false
          OR caller.dataset_creator IS TRUE
          OR caller.study_owner IS TRUE
      )
      AND (
          :library = false
          OR submitter_institution.institution_id = :libraryInstitutionId
          OR (:libraryOpenAccess AND access_management.value = 'open')
          OR EXISTS (
              SELECT 1
              FROM unnest(CAST(:libraryInstitutionNames AS text[])) AS library_institution(name)
              WHERE strpos(
                  ' ' || regexp_replace(lower(submitter_institution.institution_name), '[^[:alnum:]'']+', ' ', 'g') || ' ',
                  ' ' || trim(regexp_replace(library_institution.name, '[^[:alnum:]'']+', ' ', 'g')) || ' ') > 0
          )
          OR s.study_id IN (
              SELECT sp.study_id
              FROM study_property sp
              CROSS JOIN LATERAL (
                  SELECT CASE WHEN pg_input_is_valid(sp.value, 'jsonb')
                              THEN sp.value::jsonb -> 'tags' END AS tags
              ) parsed
              WHERE :library
                AND sp.key = 'data'
                AND CASE WHEN jsonb_typeof(parsed.tags) IN ('array', 'string')
                         THEN jsonb_exists_any(parsed.tags, CAST(:libraryStudyTags AS text[])) END
          )
          OR d.dataset_id IN (
              SELECT dp.dataset_id
              FROM dataset_property dp
              CROSS JOIN LATERAL (
                  SELECT CASE WHEN pg_input_is_valid(dp.property_value, 'jsonb')
                              THEN dp.property_value::jsonb -> 'tags' END AS tags
              ) parsed
              WHERE :library
                AND dp.schema_property = 'data'
                AND CASE WHEN jsonb_typeof(parsed.tags) IN ('array', 'string')
                         THEN jsonb_exists_any(parsed.tags, CAST(:libraryDatasetTags AS text[])) END
          )
      )
      AND (:studyScope = false OR d.study_id = :studyId)
      AND (:datasetScope = false OR d.dataset_id = ANY(CAST(:datasetIds AS int[])))
      AND (:dacScope = false OR d.dac_id = ANY(CAST(:dacIds AS int[])))
      ORDER BY d.dataset_id
      """)
  List<Integer> findVisibleDatasetIds(@BindMethods VisibleDatasetQuery query);

  /**
   * The grants that show each dataset to the caller, for datasets that {@link
   * #findVisibleDatasetIds} returned under the same query. {@code showsAssets} is false when only
   * the dataset creator grant or the submitted DAR grant shows the dataset: neither shows the study
   * or its assets.
   */
  @SqlQuery(
      """
      SELECT
          d.dataset_id,
          d.dac_id,
          d.study_id,
          d.create_user_id = :userId AS creator,
          (
              (:publicRule = false AND :ownedByCaller = false)
              OR s.study_id IS NULL
              OR s.public_visibility IS TRUE
              OR :privileged
              OR (:memberGrant AND d.dac_id = ANY(CAST(:callerDacIds AS int[])))
              OR (:dacLibrary AND d.dac_id = ANY(CAST(:dacLibraryIds AS int[])))
              OR s.create_user_id = :userId
              OR EXISTS (
                  SELECT 1
                  FROM study_property sp
                  CROSS JOIN LATERAL (
                      SELECT CASE WHEN pg_input_is_valid(sp.value, 'jsonb')
                                  THEN sp.value::jsonb END AS v
                  ) parsed
                  CROSS JOIN LATERAL jsonb_array_elements_text(
                      CASE WHEN jsonb_typeof(parsed.v) = 'array'
                           THEN parsed.v ELSE '[]'::jsonb END
                  ) AS custodian(email)
                  WHERE sp.study_id = s.study_id
                    AND sp.key = 'dataCustodianEmail'
                    AND regexp_replace(custodian.email, '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g')
                        = :email
              )
          ) IS TRUE AS shows_assets
      FROM dataset d
      LEFT JOIN study s ON s.study_id = d.study_id
      WHERE d.dataset_id = ANY(CAST(:rowIds AS int[]))
      ORDER BY d.dataset_id
      """)
  @RegisterConstructorMapper(DatasetGrants.class)
  List<DatasetGrants> findDatasetGrants(
      @BindMethods VisibleDatasetQuery query, @Bind("rowIds") List<Integer> rowIds);

  record DatasetGrants(
      int datasetId, Integer dacId, Integer studyId, boolean creator, boolean showsAssets) {}

  /**
   * Whether a study is visible to the caller, with no regard to the datasets that are published: it
   * is public, the caller is privileged or owns it, or a dataset of it is in one of the caller's
   * DACs or, with the creator grant, was created by the caller.
   */
  @SqlQuery(
      """
      SELECT EXISTS (
          SELECT 1 FROM study s
          WHERE s.study_id = :studyId
            AND (s.public_visibility IS TRUE
                 OR :privileged
                 OR (s.create_user_id = :userId
                     OR EXISTS (
                         SELECT 1
                         FROM study_property sp
                         CROSS JOIN LATERAL (
                             SELECT CASE WHEN pg_input_is_valid(sp.value, 'jsonb')
                                         THEN sp.value::jsonb END AS v
                         ) parsed
                         CROSS JOIN LATERAL jsonb_array_elements_text(
                             CASE WHEN jsonb_typeof(parsed.v) = 'array'
                                  THEN parsed.v ELSE '[]'::jsonb END
                         ) AS custodian(email)
                         WHERE sp.study_id = s.study_id
                           AND sp.key = 'dataCustodianEmail'
                           AND regexp_replace(custodian.email, '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g')
                               = :email
                     ))
                 OR EXISTS (
                     SELECT 1 FROM dataset d
                     WHERE d.study_id = s.study_id
                       AND (d.dac_id = ANY(CAST(:dacIds AS int[]))
                            OR (:datasetCreatorGrant AND d.create_user_id = :userId))))
      )
      """)
  boolean isStudyVisible(
      @Bind("studyId") int studyId,
      @Bind("userId") Integer userId,
      @Bind("email") String email,
      @Bind("privileged") boolean privileged,
      @Bind("dacIds") List<Integer> dacIds,
      @Bind("datasetCreatorGrant") boolean datasetCreatorGrant);

  /**
   * The dataset ids by alias, in one batch. The output cast is needed because {@code alias} is
   * {@code numeric} in some deployed databases.
   */
  @SqlQuery(
      """
      SELECT CAST(alias AS int) AS alias, dataset_id
      FROM dataset
      WHERE alias = ANY(CAST(:aliases AS bigint[]))
      """)
  @KeyColumn("alias")
  @ValueColumn("dataset_id")
  Map<Integer, Integer> findDatasetIdsByAlias(@Bind("aliases") List<Integer> aliases);
}
