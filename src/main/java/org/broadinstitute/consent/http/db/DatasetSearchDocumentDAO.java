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

  @SqlUpdate(
      "DELETE FROM dataset_search_document WHERE dataset_id = ANY(CAST(:datasetIds AS int[]))")
  void deleteRows(@Bind("datasetIds") List<Integer> datasetIds);
}
