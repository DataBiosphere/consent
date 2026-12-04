package org.broadinstitute.consent.http.db;

import java.util.List;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindList.EmptyHandling;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * The published datasets a search may return. A row in {@code dataset_search_document} means
 * published; the rules read the live tables, so a change has effect when it commits.
 */
public interface VisibleDatasetDAO {

  /**
   * The published datasets that pass each rule switched on, in id order. Values are trimmed as
   * Java's {@code String.trim} does.
   *
   * @param privileged Whether the caller's role sees every study that is not public
   * @param libraryInstitutionNames The library's institution names in lower case, or empty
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
          WHERE :approvedRule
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
          OR caller.dataset_creator IS TRUE
          OR caller.study_owner IS TRUE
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
          OR EXISTS (
              SELECT 1
              FROM unnest(ARRAY[<libraryInstitutionNames>]::text[]) AS library_institution(name)
              WHERE strpos(lower(submitter_institution.institution_name), library_institution.name) > 0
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
                         THEN jsonb_exists_any(parsed.tags, ARRAY[<libraryTags>]::text[]) END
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
                         THEN jsonb_exists_any(parsed.tags, ARRAY[<libraryTags>]::text[]) END
          )
      )
      ORDER BY d.dataset_id
      """)
  List<Integer> findVisibleDatasetIds(
      @Bind("userId") Integer userId,
      @Bind("email") String email,
      @Bind("privileged") boolean privileged,
      @Bind("publicRule") boolean publicRule,
      @Bind("approvedRule") boolean approvedRule,
      @Bind("ownedByCaller") boolean ownedByCaller,
      @Bind("library") boolean library,
      @Bind("libraryInstitutionId") Integer libraryInstitutionId,
      @BindList(value = "libraryInstitutionNames", onEmpty = EmptyHandling.NULL_STRING)
          List<String> libraryInstitutionNames,
      @BindList(value = "libraryTags", onEmpty = EmptyHandling.NULL_STRING)
          List<String> libraryTags);
}
