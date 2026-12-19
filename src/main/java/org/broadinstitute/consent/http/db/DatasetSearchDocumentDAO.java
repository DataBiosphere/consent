package org.broadinstitute.consent.http.db;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindMethods;
import org.jdbi.v3.sqlobject.statement.SqlBatch;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;

/**
 * The publication state of datasets and their rows in {@code dataset_search_document}. Attach it to
 * the handle of the transaction that changes the data: the locks hold until that transaction ends.
 */
public interface DatasetSearchDocumentDAO {

  record LockedDataset(int datasetId, boolean published, String name) {}

  /** The row of one dataset. The array columns hold lower-case values, as the filters compare. */
  record SearchRow(
      int datasetId,
      String document,
      String accessManagement,
      List<String> dataUseCodes,
      List<String> dataUseModifierCodes,
      List<String> dataTypes,
      Integer dacId,
      Integer participantCount,
      String soApprovalModel,
      Boolean instantApproval) {

    public SearchRow {
      dataUseCodes = lowerCase(dataUseCodes);
      dataUseModifierCodes = lowerCase(dataUseModifierCodes);
      dataTypes = lowerCase(dataTypes);
    }

    private static List<String> lowerCase(List<String> values) {
      return values == null
          ? null
          : values.stream()
              .filter(Objects::nonNull)
              .map(value -> value.toLowerCase(Locale.ROOT))
              .toList();
    }
  }

  /**
   * Share-locks the DACs in id order. A writer that locks a DAC row for update, as a rule toggle
   * must, then waits for the transaction; inserts and deletes of the DAC's rules alone do not.
   */
  @SqlQuery(
      """
      SELECT dac_id
      FROM dac
      WHERE dac_id = ANY(CAST(:dacIds AS int[]))
      ORDER BY dac_id
      FOR SHARE
      """)
  List<Integer> lockDacs(@Bind("dacIds") List<Integer> dacIds);

  /** A dataset of a DAC, under its lock, with the data use that its rule fields depend on. */
  record LockedDacDataset(int datasetId, boolean published, String dataUse) {}

  /**
   * Locks the datasets with this {@code dac_id}, in id order. A dataset that names the DAC only in
   * a property is not one of them: its rule fields do not depend on the rules of the DAC.
   */
  @RegisterConstructorMapper(LockedDacDataset.class)
  @SqlQuery(
      """
      SELECT dataset_id,
             indexed_date IS NOT NULL AS published,
             data_use
      FROM dataset
      WHERE dac_id = :dacId
      ORDER BY dataset_id
      FOR NO KEY UPDATE
      """)
  List<LockedDacDataset> lockDatasetsOfDac(@Bind("dacId") int dacId);

  /**
   * Sets the two rule fields of the rows that exist, in the columns and in the document, and leaves
   * each other field. It creates no row.
   *
   * @param instantApprovalIds the datasets of {@code datasetIds} that are eligible
   * @param soApprovalModel the value of the column: the name of the constant
   * @param documentSoApprovalModel the value in the document: the serialized name of the constant
   * @return the ids of the rows it changed
   */
  @SqlQuery(
      """
      UPDATE dataset_search_document
      SET so_approval_model = :soApprovalModel,
          instant_approval = dataset_id = ANY(CAST(:instantApprovalIds AS int[])),
          document = jsonb_set(
              jsonb_set(
                  document, '{soApprovalModel}', to_jsonb(CAST(:documentSoApprovalModel AS text))),
              '{instantApprovalEligible}',
              to_jsonb(dataset_id = ANY(CAST(:instantApprovalIds AS int[])))),
          update_date = now()
      WHERE dataset_id = ANY(CAST(:datasetIds AS int[]))
      RETURNING dataset_id
      """)
  List<Integer> updateRuleFields(
      @Bind("datasetIds") List<Integer> datasetIds,
      @Bind("instantApprovalIds") List<Integer> instantApprovalIds,
      @Bind("soApprovalModel") String soApprovalModel,
      @Bind("documentSoApprovalModel") String documentSoApprovalModel);

  /**
   * Locks the DAC against the share locks of {@link #lockDacs}, as a rule toggle must: a write that
   * builds a search row for the DAC then waits for the toggle, and the toggle for it.
   */
  @SqlQuery(
      """
      SELECT dac_id
      FROM dac
      WHERE dac_id = :dacId
        AND deleted IS NOT TRUE
      FOR NO KEY UPDATE
      """)
  List<Integer> lockDacForUpdate(@Bind("dacId") int dacId);

  /**
   * The datasets of the DAC, in id order: each with that {@code dac_id} and each that names it in a
   * {@code dataAccessCommitteeId} property. These are the datasets {@link #findDacIds} maps to the
   * DAC: the property is a number as text, and both queries compare it as a number.
   */
  @SqlQuery(
      """
      SELECT d.dataset_id
      FROM dataset d
      WHERE d.dac_id = :dacId
         OR EXISTS (
             SELECT 1
             FROM dataset_property dp
             WHERE dp.dataset_id = d.dataset_id
               AND dp.schema_property = 'dataAccessCommitteeId'
               AND CASE
                     WHEN dp.property_value ~ '^[0-9]{1,9}$'
                     THEN CAST(dp.property_value AS int)
                   END = :dacId)
      ORDER BY d.dataset_id
      """)
  List<Integer> findDatasetIdsOfDac(@Bind("dacId") int dacId);

  /** The published datasets of {@link #findDatasetIdsOfDac}. */
  @SqlQuery(
      """
      SELECT d.dataset_id
      FROM dataset d
      WHERE d.indexed_date IS NOT NULL
        AND (d.dac_id = :dacId
         OR EXISTS (
             SELECT 1
             FROM dataset_property dp
             WHERE dp.dataset_id = d.dataset_id
               AND dp.schema_property = 'dataAccessCommitteeId'
               AND CASE
                     WHEN dp.property_value ~ '^[0-9]{1,9}$'
                     THEN CAST(dp.property_value AS int)
                   END = :dacId))
      ORDER BY d.dataset_id
      """)
  List<Integer> findPublishedDatasetIdsOfDac(@Bind("dacId") int dacId);

  /**
   * The DACs of the datasets: each {@code dac_id} and each DAC a {@code dataAccessCommitteeId}
   * property names.
   */
  @SqlQuery(
      """
      SELECT dac_id
      FROM (
          SELECT dac_id
          FROM dataset
          WHERE dataset_id = ANY(CAST(:datasetIds AS int[]))
            AND dac_id IS NOT NULL
          UNION
          SELECT CAST(property_value AS int)
          FROM dataset_property
          WHERE dataset_id = ANY(CAST(:datasetIds AS int[]))
            AND schema_property = 'dataAccessCommitteeId'
            AND property_value ~ '^[0-9]{1,9}$'
      ) dacs
      ORDER BY dac_id
      """)
  List<Integer> findDacIds(@Bind("datasetIds") List<Integer> datasetIds);

  /**
   * The datasets whose document holds, or would hold, the user's name, email or institution: as the
   * dataset's creator or last updater or its study's creator, now or in a row written before that
   * link changed.
   */
  @SqlQuery(
      """
      SELECT d.dataset_id
      FROM dataset d
      LEFT JOIN study s ON s.study_id = d.study_id
      WHERE d.create_user_id = :userId
         OR d.update_user_id = :userId
         OR s.create_user_id = :userId
      UNION
      SELECT r.dataset_id
      FROM dataset_search_document r
      WHERE r.document ->> 'createUserId' = CAST(:userId AS text)
         OR r.document -> 'submitter' ->> 'userId' = CAST(:userId AS text)
         OR r.document -> 'updateUser' ->> 'userId' = CAST(:userId AS text)
         OR r.document -> 'study' ->> 'dataSubmitterId' = CAST(:userId AS text)
      ORDER BY dataset_id
      """)
  List<Integer> findDatasetIdsWithUser(@Bind("userId") Integer userId);

  /** Locks the datasets that exist, in id order. */
  @RegisterConstructorMapper(LockedDataset.class)
  @SqlQuery(
      """
      SELECT dataset_id,
             indexed_date IS NOT NULL AS published,
             name
      FROM dataset
      WHERE dataset_id = ANY(CAST(:datasetIds AS int[]))
      ORDER BY dataset_id
      FOR NO KEY UPDATE
      """)
  List<LockedDataset> lockDatasets(@Bind("datasetIds") List<Integer> datasetIds);

  @SqlUpdate(
      """
      UPDATE dataset
      SET indexed_date = now()
      WHERE dataset_id = ANY(CAST(:datasetIds AS int[]))
        AND indexed_date IS NULL
      """)
  void setIndexedDate(@Bind("datasetIds") List<Integer> datasetIds);

  @SqlUpdate(
      """
      UPDATE dataset
      SET indexed_date = NULL
      WHERE dataset_id = ANY(CAST(:datasetIds AS int[]))
        AND indexed_date IS NOT NULL
      """)
  void clearIndexedDate(@Bind("datasetIds") List<Integer> datasetIds);

  @SqlBatch(
      """
      INSERT INTO dataset_search_document (
          dataset_id, document, access_management, data_use_codes, data_use_modifier_codes,
          data_types, dac_id, participant_count, so_approval_model, instant_approval)
      VALUES (
          :datasetId, CAST(:document AS jsonb), :accessManagement,
          CAST(:dataUseCodes AS text[]), CAST(:dataUseModifierCodes AS text[]),
          CAST(:dataTypes AS text[]), :dacId, :participantCount, :soApprovalModel,
          :instantApproval)
      ON CONFLICT (dataset_id) DO UPDATE SET
          document = EXCLUDED.document,
          access_management = EXCLUDED.access_management,
          data_use_codes = EXCLUDED.data_use_codes,
          data_use_modifier_codes = EXCLUDED.data_use_modifier_codes,
          data_types = EXCLUDED.data_types,
          dac_id = EXCLUDED.dac_id,
          participant_count = EXCLUDED.participant_count,
          so_approval_model = EXCLUDED.so_approval_model,
          instant_approval = EXCLUDED.instant_approval,
          update_date = now()
      """)
  void writeRows(@BindMethods List<SearchRow> rows);

  /**
   * Replaces the indexed search text of the datasets with the values in their search rows. Call it
   * after {@link #writeRows}, in the same transaction and under the same dataset locks.
   *
   * @param fieldPaths the fields to index
   */
  default void writeSearchText(List<Integer> datasetIds, List<String> fieldPaths) {
    deleteSearchText(datasetIds);
    insertSearchText(datasetIds, fieldPaths);
  }

  @SqlUpdate("DELETE FROM dataset_search_text WHERE dataset_id = ANY(CAST(:datasetIds AS int[]))")
  void deleteSearchText(@Bind("datasetIds") List<Integer> datasetIds);

  /** Adds one row for each value that has a word. Call {@link #writeSearchText} instead. */
  @SqlUpdate(
      """
      INSERT INTO dataset_search_text (dataset_id, field_path, search_vector)
      SELECT sd.dataset_id, paths.field_path, vector.search_vector
      FROM dataset_search_document sd
      CROSS JOIN unnest(CAST(:fieldPaths AS text[])) AS paths(field_path)
      CROSS JOIN LATERAL jsonb_path_query(
          sd.document, CAST('$.' || paths.field_path || '[*]' AS jsonpath)
      ) AS field(value)
      CROSS JOIN LATERAL (
        SELECT dataset_phrase_search_vector(field.value #>> '{}') AS search_vector
        OFFSET 0
      ) AS vector
      WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
        AND jsonb_typeof(field.value) IN ('string', 'number')
        AND length(vector.search_vector) > 0
      """)
  void insertSearchText(
      @Bind("datasetIds") List<Integer> datasetIds, @Bind("fieldPaths") List<String> fieldPaths);

  /**
   * Replaces the indexed text of the studies of the datasets, once for each study. Call it after
   * {@link #writeRows}, when the transaction holds each DAC, study and dataset lock that it needs.
   */
  default void writeStudySearchText(List<Integer> datasetIds, List<String> fieldPaths) {
    List<Integer> studyIds = findStudyIds(datasetIds);
    lockStudySearch(studyIds);
    deleteStudySearchText(studyIds);
    insertStudySearchText(datasetIds, fieldPaths);
  }

  /** The studies of the datasets, in id order. */
  @SqlQuery(
      """
      SELECT DISTINCT study_id
      FROM dataset
      WHERE dataset_id = ANY(CAST(:datasetIds AS int[]))
        AND study_id IS NOT NULL
      ORDER BY study_id
      """)
  List<Integer> findStudyIds(@Bind("datasetIds") List<Integer> datasetIds);

  /** Locks the row of each study in id order, and creates it if needed. */
  @SqlUpdate(
      """
      INSERT INTO study_search (study_id)
      SELECT study_id
      FROM unnest(CAST(:studyIds AS int[])) AS studies(study_id)
      ORDER BY study_id
      ON CONFLICT (study_id) DO UPDATE SET study_id = EXCLUDED.study_id
      """)
  void lockStudySearch(@Bind("studyIds") List<Integer> studyIds);

  /**
   * Locks each study that has indexed text and no search row, in id order. A write that holds the
   * lock can add a row before this returns, so {@link #deleteStudySearchWithoutRows} checks again.
   */
  @SqlQuery(
      """
      SELECT ss.study_id
      FROM study_search ss
      WHERE NOT EXISTS (
          SELECT 1
          FROM dataset d
          JOIN dataset_search_document sd ON sd.dataset_id = d.dataset_id
          WHERE d.study_id = ss.study_id)
      ORDER BY ss.study_id
      FOR UPDATE OF ss
      """)
  List<Integer> lockStudySearchWithoutRows();

  /** The studies that were indexed but have no search row left, in id order. */
  @SqlQuery(
      """
      SELECT ss.study_id
      FROM study_search ss
      WHERE NOT EXISTS (
          SELECT 1
          FROM dataset d
          JOIN dataset_search_document sd ON sd.dataset_id = d.dataset_id
          WHERE d.study_id = ss.study_id)
      ORDER BY ss.study_id
      """)
  List<Integer> findStudySearchWithoutRows();

  @SqlUpdate(
      """
      DELETE FROM study_search ss
      WHERE ss.study_id = ANY(CAST(:studyIds AS int[]))
        AND NOT EXISTS (
          SELECT 1
          FROM dataset d
          JOIN dataset_search_document sd ON sd.dataset_id = d.dataset_id
          WHERE d.study_id = ss.study_id)
      """)
  void deleteStudySearchWithoutRows(@Bind("studyIds") List<Integer> studyIds);

  @SqlUpdate("DELETE FROM study_search_text WHERE study_id = ANY(CAST(:studyIds AS int[]))")
  void deleteStudySearchText(@Bind("studyIds") List<Integer> studyIds);

  @SqlUpdate(
      """
      INSERT INTO study_search_text (study_id, field_path, search_vector)
      SELECT source.study_id, paths.field_path, vector.search_vector
      FROM (
        SELECT DISTINCT ON (d.study_id) d.study_id, sd.document
        FROM dataset d
        JOIN dataset_search_document sd ON sd.dataset_id = d.dataset_id
        WHERE d.dataset_id = ANY(CAST(:datasetIds AS int[]))
          AND d.study_id IS NOT NULL
        ORDER BY d.study_id, d.dataset_id
      ) AS source
      CROSS JOIN unnest(CAST(:fieldPaths AS text[])) AS paths(field_path)
      CROSS JOIN LATERAL jsonb_path_query(
          source.document, CAST('$.' || paths.field_path || '[*]' AS jsonpath)
      ) AS field(value)
      CROSS JOIN LATERAL (
        SELECT dataset_phrase_search_vector(field.value #>> '{}') AS search_vector
        OFFSET 0
      ) AS vector
      WHERE jsonb_typeof(field.value) IN ('string', 'number')
        AND length(vector.search_vector) > 0
      """)
  void insertStudySearchText(
      @Bind("datasetIds") List<Integer> datasetIds, @Bind("fieldPaths") List<String> fieldPaths);

  @SqlUpdate(
      "DELETE FROM dataset_search_document WHERE dataset_id = ANY(CAST(:datasetIds AS int[]))")
  void deleteRows(@Bind("datasetIds") List<Integer> datasetIds);

  /**
   * The published datasets without a search row or without indexed search text of its own or of its
   * study, in id order. A row written with its text always has some, since each document has an
   * identifier.
   */
  @SqlQuery(
      """
      SELECT d.dataset_id
      FROM dataset d
      LEFT JOIN dataset_search_document r ON r.dataset_id = d.dataset_id
      WHERE d.indexed_date IS NOT NULL
        AND (r.dataset_id IS NULL
         OR NOT EXISTS (
             SELECT 1 FROM dataset_search_text t WHERE t.dataset_id = d.dataset_id)
         OR (d.study_id IS NOT NULL AND NOT EXISTS (
             SELECT 1 FROM study_search ss WHERE ss.study_id = d.study_id)))
      ORDER BY d.dataset_id
      """)
  List<Integer> findPublishedWithoutRowOrText();

  /** The search rows of datasets that are not published, in id order. */
  @SqlQuery(
      """
      SELECT r.dataset_id
      FROM dataset_search_document r
      JOIN dataset d ON d.dataset_id = r.dataset_id
      WHERE d.indexed_date IS NULL
      ORDER BY r.dataset_id
      """)
  List<Integer> findRowsWithoutPublication();

  /** Up to {@code limit} published datasets after {@code afterDatasetId}, in id order. */
  @SqlQuery(
      """
      SELECT dataset_id
      FROM dataset
      WHERE indexed_date IS NOT NULL
        AND dataset_id > :afterDatasetId
      ORDER BY dataset_id
      LIMIT :limit
      """)
  List<Integer> findPublishedDatasetIds(
      @Bind("afterDatasetId") int afterDatasetId, @Bind("limit") int limit);
}
