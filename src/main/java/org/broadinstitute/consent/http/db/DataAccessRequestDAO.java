package org.broadinstitute.consent.http.db;

import java.sql.Timestamp;
import java.util.Date;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.db.mapper.DarMetricsSummaryMapper;
import org.broadinstitute.consent.http.db.mapper.DataAccessRequestMapper;
import org.broadinstitute.consent.http.db.mapper.DataAccessRequestReducer;
import org.broadinstitute.consent.http.models.DarDataset;
import org.broadinstitute.consent.http.models.DarMetricsSummary;
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.jdbi.v3.json.Json;
import org.jdbi.v3.json.internal.JsonArgumentFactory;
import org.jdbi.v3.sqlobject.config.RegisterArgumentFactory;
import org.jdbi.v3.sqlobject.config.RegisterRowMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.customizer.BindBean;
import org.jdbi.v3.sqlobject.customizer.BindList;
import org.jdbi.v3.sqlobject.customizer.BindList.EmptyHandling;
import org.jdbi.v3.sqlobject.statement.GetGeneratedKeys;
import org.jdbi.v3.sqlobject.statement.SqlBatch;
import org.jdbi.v3.sqlobject.statement.SqlQuery;
import org.jdbi.v3.sqlobject.statement.SqlUpdate;
import org.jdbi.v3.sqlobject.statement.UseRowReducer;
import org.jdbi.v3.sqlobject.transaction.Transactional;

/**
 * For all json queries, note the double `??` for jdbi3 escaped jsonb operators: <a
 * href="https://jdbi.org/#_postgresql">...</a>
 */
@RegisterRowMapper(DataAccessRequestMapper.class)
public interface DataAccessRequestDAO extends Transactional<DataAccessRequestDAO> {

  /**
   * Lock before checking closeout state; retain the lock until all mutations commit. Call inside
   * inTransaction: on-demand DAOs from the same Jdbi share that transaction's scoped handle.
   */
  @SqlQuery(
      "SELECT collection_id FROM dar_collection WHERE collection_id = :collectionId FOR UPDATE")
  Integer lockCollection(@Bind("collectionId") Integer collectionId);

  /**
   * Lock one DAR row until the transaction commits. NO KEY UPDATE is the lock a plain UPDATE takes,
   * so it doesn't block inserts that reference the row by foreign key. Lock the DAR before its
   * collection, the order a draft edit uses.
   */
  @SqlQuery(
      """
      SELECT reference_id FROM data_access_request
      WHERE reference_id = :referenceId
      FOR NO KEY UPDATE
      """)
  String lockDataAccessRequest(@Bind("referenceId") String referenceId);

  /**
   * Whether anything refers to the file at this bucket location: a DAR's document fields, or a file
   * storage object (DAAs, dataset and draft files share the bucket and store gs:// URIs).
   */
  @SqlQuery(
      """
      SELECT EXISTS (SELECT 1 FROM data_access_request
          WHERE data ->> 'irbDocumentLocation' = :location
            OR data ->> 'collaborationLetterLocation' = :location)
        OR EXISTS (SELECT 1 FROM file_storage_object
          WHERE right(gcs_file_uri, length(:location) + 1) = '/' || :location)
      """)
  boolean isDocumentReferenced(@Bind("location") String location);

  /** Records a DAR document file deleted from the bucket. */
  @SqlUpdate(
      """
      INSERT INTO dar_document_deletion (reference_id, document_type, blob_name, reason, user_id)
      VALUES (:referenceId, :documentType, :blobName, :reason, :userId)
      """)
  void insertDocumentDeletion(
      @Bind("referenceId") String referenceId,
      @Bind("documentType") String documentType,
      @Bind("blobName") String blobName,
      @Bind("reason") String reason,
      @Bind("userId") Integer userId);

  /** Lock in a stable order for vote batches spanning multiple collections. */
  @SqlQuery(
      """
      SELECT collection_id FROM dar_collection
      WHERE collection_id IN (
          SELECT collection_id FROM data_access_request WHERE reference_id IN (<referenceIds>)
      )
      ORDER BY collection_id FOR UPDATE
      """)
  List<Integer> lockCollectionsForReferenceIds(@BindList("referenceIds") List<String> referenceIds);

  @SqlQuery(
      """
      SELECT DISTINCT dd.dataset_id
      FROM data_access_request dar
      INNER JOIN dar_dataset dd ON dd.reference_id = dar.reference_id
      WHERE dar.collection_id = :collectionId AND dar.submission_date IS NOT NULL
      ORDER BY dd.dataset_id
      """)
  List<Integer> findDatasetIdsByCollectionId(@Bind("collectionId") Integer collectionId);

  /**
   * Whether the DAR can still be reviewed as the caller read it: submitted with this submission
   * date, and not canceled. False for a draft, for a DAR whose submission date changed since the
   * caller read it, and for a DAR its researcher canceled. The chair, auto-open and DAC automation
   * paths check this under the collection lock; auto-open after a signing official's approval
   * checks DarCollectionService.isStillApproved instead, which also rejects a canceled DAR.
   * Compared to the millisecond: the column keeps microseconds (every submission writes NOW()), but
   * a Java Date, a bound Date and a Gson copy of a collection keep only milliseconds.
   */
  @SqlQuery(
      """
      SELECT EXISTS (
          SELECT 1 FROM data_access_request
          WHERE reference_id = :referenceId
            AND date_trunc('milliseconds', submission_date)
                = date_trunc('milliseconds', CAST(:submissionDate AS timestamptz))
            AND LOWER(data->>'status') IS DISTINCT FROM 'canceled'
      )
      """)
  boolean isUnderReviewAt(
      @Bind("referenceId") String referenceId, @Bind("submissionDate") Date submissionDate);

  @SqlQuery(
      """
      SELECT EXISTS (
          SELECT 1 FROM data_access_request
          WHERE collection_id = :collectionId AND submission_date IS NOT NULL
              AND parent_id IS NOT NULL AND data ->> 'closeoutSupplement' IS NOT NULL
      )
      """)
  boolean hasSubmittedCloseout(@Bind("collectionId") Integer collectionId);

  /**
   * Whether any DAR in the collection has an election, of any type or status. Archived and canceled
   * elections count: they show the collection has been under DAC review.
   */
  @SqlQuery(
      """
      SELECT EXISTS (
          SELECT 1 FROM data_access_request dar
          INNER JOIN election e ON e.reference_id = dar.reference_id
          WHERE dar.collection_id = :collectionId
      )
      """)
  boolean hasElectionsInCollection(@Bind("collectionId") Integer collectionId);

  @SqlQuery(
      """
      SELECT EXISTS (
          SELECT 1 FROM data_access_request dar
          INNER JOIN data_access_request closeout ON closeout.collection_id = dar.collection_id
          WHERE dar.reference_id IN (<referenceIds>) AND closeout.submission_date IS NOT NULL
              AND closeout.parent_id IS NOT NULL
              AND closeout.data ->> 'closeoutSupplement' IS NOT NULL
      )
      """)
  boolean hasSubmittedCloseoutForReferenceIds(@BindList("referenceIds") List<String> referenceIds);

  /** Whether any of these DARs was canceled by its researcher. */
  @SqlQuery(
      """
      SELECT EXISTS (
          SELECT 1 FROM data_access_request
          WHERE reference_id IN (<referenceIds>) AND LOWER(data->>'status') = 'canceled'
      )
      """)
  boolean hasCanceledForReferenceIds(@BindList("referenceIds") List<String> referenceIds);

  /**
   * Find all non-draft/partial DataAccessRequests
   *
   * @return List<DataAccessRequest>
   */
  @UseRowReducer(DataAccessRequestReducer.class)
  @SqlQuery(
      """
          SELECT collection.dar_code, dd.dataset_id, dar.id, dar.reference_id, dar.collection_id,
            dar.parent_id, dar.user_id, dar.create_date, dar.submission_date, dar.update_date,
            dar.data, dar.era_commons_id, dar.admin_dar_notes, dar.approving_so_id, dar.approving_so_timestamp,
            dar.requires_so_approval
          FROM data_access_request dar
          LEFT JOIN dar_dataset dd on dd.reference_id = dar.reference_id
          LEFT JOIN dar_collection collection on collection.collection_id = dar.collection_id
          WHERE dar.submission_date is not null
          AND (LOWER(dar.data->>'status') != 'archived' OR dar.data->>'status' IS NULL)""")
  List<DataAccessRequest> findAllDataAccessRequests();

  /**
   * This query finds DARs submitted within the last year on dar-dataset combinations where the most
   * recent vote is true. The query accomplishes this by creating a view that is a grouping of
   * election reference ids and LAST vote in the group of final votes for all data access elections.
   * We need to group them due to the case of multiple elections on a dar-dataset request. Election
   * 1 may have been denied. Election 2 may have been approved. Election 3 may have been denied
   * again. When we partition over the election reference id, we'll get all final votes. The
   * `LAST_VALUE` function selects the last result in the partition, which would be `FALSE` in the
   * example above. Outside the JOIN, we filter on groupings where the final vote value is `TRUE` so
   * the denied election in the example would be filtered out.
   *
   * @param datasetId The dataset id
   * @return List of approved DARs for the dataset
   */
  @UseRowReducer(DataAccessRequestReducer.class)
  @SqlQuery(
      """
      SELECT dar.id, dar.reference_id, dar.collection_id, dar.parent_id,
        dar.user_id, dar.create_date, dar.submission_date, dar.update_date,
        dar.data,
        dd.dataset_id, collection.dar_code, dar.era_commons_id, dar.admin_dar_notes,
        dar.approving_so_id, dar.approving_so_timestamp, dar.requires_so_approval
      FROM data_access_request dar
      LEFT JOIN dar_collection collection on collection.collection_id = dar.collection_id
      INNER JOIN dar_dataset dd ON dd.reference_id = dar.reference_id
               INNER JOIN (
                SELECT DISTINCT e.reference_id, e.dataset_id, LAST_VALUE(v.vote)
                    OVER(
                        PARTITION BY e.reference_id, e.dataset_id
                        ORDER BY v.create_date
                        RANGE BETWEEN
                            UNBOUNDED PRECEDING AND
                            UNBOUNDED FOLLOWING
                        ) last_vote
                  FROM election e
                    INNER JOIN vote v ON e.election_id = v.election_id AND v.vote IS NOT NULL
                    AND LOWER(e.election_type) = 'dataaccess'
                    AND LOWER(v.type) IN ('final', 'radar_approve')) final_access_vote ON final_access_vote.reference_id = dar.reference_id AND final_access_vote.dataset_id = dd.dataset_id
      WHERE dd.dataset_id = :datasetId
      AND dar.submission_date > now() - interval '8760 hours'
      AND final_access_vote.last_vote = TRUE
      AND (LOWER(dar.data->>'status') NOT IN ('archived', 'canceled')
          OR dar.data->>'status' IS NULL)
      -- Exclude DARs that have a closeoutSupplement
      AND dar.collection_id NOT IN (
        SELECT DISTINCT collection_id
        FROM data_access_request
        WHERE submission_date IS NOT NULL AND parent_id IS NOT NULL
          AND data ->> 'closeoutSupplement' IS NOT NULL)
      """)
  List<DataAccessRequest> findApprovedDARsByDatasetId(@Bind("datasetId") Integer datasetId);

  /**
   * Returns one {@link DarMetricsSummary} per DAR collection holding an approval on the given
   * dataset, ordered by DAR code ascending. Unlike {@link #findApprovedDARsByDatasetId(Integer)
   * findApprovedDARsByDatasetId}, expired DARs are included so they appear in dataset usage
   * metrics.
   *
   * <p>A collection is included when at least one submitted DAR in it, neither archived nor
   * canceled, was approved on this dataset by its most recently cast {@code final} or {@code
   * radar_approve} vote. The approval has to be on this dataset: one DAR can be granted some of the
   * datasets it asks for and denied the rest, and a dataset it was denied has nothing to report.
   * Follow-on submissions qualify a collection only on the same terms: a progress report gets its
   * own election and counts once that election approves it, while a closeout has no election at all
   * and so never does. Otherwise either could speak for an approval that was never given.
   *
   * <p>Each summary is sourced from the most recently submitted DAR that qualified the collection,
   * so it always describes a granted request. Only the fields needed for dataset usage metrics are
   * selected, and the requester's institution is among them while their name is not.
   *
   * @param datasetId the dataset to filter by
   * @return list of {@link DarMetricsSummary}, one per qualifying collection, ordered by {@code
   *     dar_code}
   */
  @RegisterRowMapper(DarMetricsSummaryMapper.class)
  @SqlQuery(
      """
          WITH qualifying_dars AS (
              -- approval_date is when the DAC approved the DAR on this dataset: the deciding
              -- vote's update date, never its create date, which is when the election opened.
              -- It is null for a vote cast before update dates were recorded, and an unknown
              -- date makes the earliest one unknown, so MIN must not skip it.
              SELECT dar.reference_id, dar.collection_id,
                  CASE WHEN BOOL_AND(final_access_vote.decision_date IS NOT NULL)
                       THEN MIN(final_access_vote.decision_date) END AS approval_date
              FROM data_access_request dar
              INNER JOIN dar_dataset dd ON dd.reference_id = dar.reference_id
              INNER JOIN (
                  -- The most recently cast vote across the pair's elections, as the SO dashboard
                  -- ranks it, so a reopened pair keeps its grant until the new election decides
                  SELECT DISTINCT ON (e.reference_id, e.dataset_id)
                      e.reference_id, e.dataset_id, v.vote AS last_vote,
                      v.update_date AS decision_date
                  FROM election e
                  INNER JOIN vote v ON v.election_id = e.election_id
                      AND v.vote IS NOT NULL
                      AND LOWER(v.type) IN ('final', 'radar_approve')
                  WHERE LOWER(e.election_type) = 'dataaccess' AND e.dataset_id = :datasetId
                  ORDER BY e.reference_id, e.dataset_id,
                      COALESCE(v.update_date, v.create_date) DESC, v.vote_id DESC
              ) final_access_vote ON final_access_vote.reference_id = dar.reference_id
                  AND final_access_vote.dataset_id = dd.dataset_id
              WHERE dd.dataset_id = :datasetId
                  AND dar.submission_date IS NOT NULL
                  AND final_access_vote.last_vote = TRUE
                  AND (LOWER(dar.data->>'status') NOT IN ('archived', 'canceled')
                      OR dar.data->>'status' IS NULL)
              GROUP BY dar.reference_id, dar.collection_id
          ), approved_collections AS (
              -- One row per collection, carrying the day access to this dataset began, when the
              -- DAC first approved an original DAR, and when it approved each renewing progress
              -- report. A collection saved as several original DARs has no approval date if any
              -- of them was approved undated. A closeout renews nothing, so it never contributes
              -- a renewal date, and neither does a report with no approval date.
              SELECT q.collection_id, MIN(dar.submission_date) AS first_submission,
                  CASE WHEN BOOL_AND(q.approval_date IS NOT NULL)
                                FILTER (WHERE dar.parent_id IS NULL)
                       THEN MIN(q.approval_date) FILTER (WHERE dar.parent_id IS NULL)
                       END AS approval_date,
                  ARRAY_AGG(q.approval_date ORDER BY q.approval_date) FILTER (
                      WHERE dar.parent_id IS NOT NULL
                          AND dar.data ->> 'closeoutSupplement' IS NULL
                          AND q.approval_date IS NOT NULL) AS progress_report_approval_dates
              FROM qualifying_dars q
              INNER JOIN data_access_request dar ON dar.reference_id = q.reference_id
              GROUP BY q.collection_id
          ), closeouts AS (
              -- A closeout revokes access the day it is filed, ending the grant before its term
              -- runs out. It closes the whole collection rather than only the datasets its own
              -- report names, which is how findApprovedDARsByDatasetId, findDatasetApprovalsByDar
              -- and DatasetDAO.findApprovedDatasetsByUserId already treat one.
              SELECT dar.collection_id, MAX(dar.submission_date) AS closeout_date
              FROM data_access_request dar
              WHERE dar.submission_date IS NOT NULL
                  AND dar.parent_id IS NOT NULL
                  AND dar.data ->> 'closeoutSupplement' IS NOT NULL
              GROUP BY dar.collection_id
          )
          SELECT
              c.dar_code,
              approved_collections.first_submission AS submission_date,
              latest_dar.submission_date AS expiration_basis_date,
              closeouts.closeout_date,
              -- The database clock wrote the dates above, so the mapper tells whether access has
              -- lapsed as of the same clock
              NOW() AS as_of,
              approved_collections.approval_date,
              approved_collections.progress_report_approval_dates,
              latest_dar.reference_id,
              latest_dar.update_date,
              latest_dar.data ->> 'projectTitle' AS project_title,
              latest_dar.data ->> 'nonTechRus' AS non_tech_rus,
              latest_dar.data ->> 'rus' AS rus,
              -- The requester's institution, but never their name: the pages show where a grant
              -- went, not who holds it. The institution's recorded name shows once it is deleted.
              COALESCE(i.institution_name, recorded_dar.institution_name) AS institution_name
          FROM dar_collection c
          INNER JOIN approved_collections ON c.collection_id = approved_collections.collection_id
          -- Source the summary from the most recently submitted DAR in the collection that itself
          -- qualified, as the study-scoped query does. Constraining to the qualifying DARs, rather
          -- than to anything submitted against :datasetId, keeps a collection whose newest DAR
          -- targets a different dataset from being dropped and keeps a pending progress report
          -- from standing in for the grant - which would have shown its submitter as the PI.
          INNER JOIN (
              SELECT DISTINCT ON (dar.collection_id) dar.*
              FROM data_access_request dar
              INNER JOIN qualifying_dars q ON q.reference_id = dar.reference_id
              WHERE (LOWER(dar.data->>'status') != 'archived' OR dar.data->>'status' IS NULL)
              ORDER BY dar.collection_id, dar.submission_date DESC, dar.id DESC
          ) latest_dar ON latest_dar.collection_id = c.collection_id
          LEFT JOIN closeouts ON closeouts.collection_id = c.collection_id
          -- The earliest institution recorded in the collection, so a later progress report never
          -- moves the grant; the original submitter's current one if none was ever recorded
          LEFT JOIN (
              SELECT DISTINCT ON (dar.collection_id) dar.collection_id, dar.user_id,
                  dar.institution_id, dar.institution_name, dar.institution_snapshot_date
              FROM data_access_request dar
              INNER JOIN approved_collections ac ON ac.collection_id = dar.collection_id
              WHERE dar.submission_date IS NOT NULL
              ORDER BY dar.collection_id, dar.institution_snapshot_date IS NULL, dar.submission_date,
                  dar.id
          ) recorded_dar ON recorded_dar.collection_id = c.collection_id
          LEFT JOIN users u ON u.user_id = COALESCE(recorded_dar.user_id, latest_dar.user_id)
          LEFT JOIN institution i ON i.institution_id =
              CASE WHEN recorded_dar.institution_snapshot_date IS NOT NULL
                   THEN recorded_dar.institution_id ELSE u.institution_id END
          ORDER BY c.dar_code
      """)
  List<DarMetricsSummary> findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(
      @Bind("datasetId") Integer datasetId);

  /**
   * The study-scoped counterpart of {@link
   * #findSummaryMetricApprovedDARsByDatasetIdIncludesExpired(Integer)}. A DAR qualifies when it was
   * approved on at least one of the study's datasets; each summary is sourced from the most
   * recently submitted qualifying DAR in the collection. A grant denied on one dataset but approved
   * on another in the same study still appears here, having been granted access to the study, even
   * though the denied dataset's own page omits it. Doing the whole study in one round trip avoids
   * re-running this query once per dataset.
   *
   * <p>The display record has to come from a qualifying DAR rather than from whatever the
   * collection's newest submission happens to be. This section presents each row as a granted
   * request, and {@link DarMetricsSummaryMapper} derives the current/expired chip from the sourced
   * DAR's submission date as of the database clock ({@code as_of}); a progress report still
   * awaiting the outcome of its own election would otherwise overwrite the grant's title, RUS, and
   * date and reset it to "current".
   *
   * @param studyId the study to filter by
   * @return list of {@link DarMetricsSummary}, one per qualifying collection, newest grant first
   */
  @RegisterRowMapper(DarMetricsSummaryMapper.class)
  @SqlQuery(
      """
          WITH study_datasets AS (
              SELECT dataset_id FROM dataset WHERE study_id = :studyId
          ), qualifying_dars AS (
              -- approval_date is when the DAC first approved the DAR on one of the study's
              -- datasets, read from the deciding vote as in the dataset-scoped query. It is null
              -- when any of those approvals is undated: that one may have been the first.
              SELECT dar.reference_id, dar.collection_id,
                  CASE WHEN BOOL_AND(final_access_vote.decision_date IS NOT NULL)
                       THEN MIN(final_access_vote.decision_date) END AS approval_date
              FROM data_access_request dar
              INNER JOIN dar_dataset dd ON dd.reference_id = dar.reference_id
              INNER JOIN study_datasets sd ON sd.dataset_id = dd.dataset_id
              INNER JOIN (
                  -- The most recently cast vote, as in the dataset-scoped query
                  SELECT DISTINCT ON (e.reference_id, e.dataset_id)
                      e.reference_id, e.dataset_id, v.vote AS last_vote,
                      v.update_date AS decision_date
                  FROM election e
                  -- Bound to the study's datasets here, not after: the outer join to dd.dataset_id
                  -- cannot be pushed in, so without this every dataaccess election in the table is
                  -- ranked to answer for a study with a handful of datasets.
                  INNER JOIN study_datasets sds ON sds.dataset_id = e.dataset_id
                  INNER JOIN vote v ON v.election_id = e.election_id
                      AND v.vote IS NOT NULL
                      AND LOWER(v.type) IN ('final', 'radar_approve')
                  WHERE LOWER(e.election_type) = 'dataaccess'
                  ORDER BY e.reference_id, e.dataset_id,
                      COALESCE(v.update_date, v.create_date) DESC, v.vote_id DESC
              ) final_access_vote ON final_access_vote.reference_id = dar.reference_id
                  AND final_access_vote.dataset_id = dd.dataset_id
              WHERE dar.submission_date IS NOT NULL
                  AND final_access_vote.last_vote = TRUE
                  AND (LOWER(dar.data->>'status') NOT IN ('archived', 'canceled')
                      OR dar.data->>'status' IS NULL)
              GROUP BY dar.reference_id, dar.collection_id
          ), approved_collections AS (
              -- One row per collection, carrying the day access to this study began and the
              -- approval and renewal dates, as in the dataset-scoped query
              SELECT q.collection_id, MIN(dar.submission_date) AS first_submission,
                  CASE WHEN BOOL_AND(q.approval_date IS NOT NULL)
                                FILTER (WHERE dar.parent_id IS NULL)
                       THEN MIN(q.approval_date) FILTER (WHERE dar.parent_id IS NULL)
                       END AS approval_date,
                  ARRAY_AGG(q.approval_date ORDER BY q.approval_date) FILTER (
                      WHERE dar.parent_id IS NOT NULL
                          AND dar.data ->> 'closeoutSupplement' IS NULL
                          AND q.approval_date IS NOT NULL) AS progress_report_approval_dates
              FROM qualifying_dars q
              INNER JOIN data_access_request dar ON dar.reference_id = q.reference_id
              GROUP BY q.collection_id
          ), closeouts AS (
              -- A closeout closes the whole collection, as in the dataset-scoped query above
              SELECT dar.collection_id, MAX(dar.submission_date) AS closeout_date
              FROM data_access_request dar
              WHERE dar.submission_date IS NOT NULL
                  AND dar.parent_id IS NOT NULL
                  AND dar.data ->> 'closeoutSupplement' IS NOT NULL
              GROUP BY dar.collection_id
          )
          SELECT
              c.dar_code,
              approved_collections.first_submission AS submission_date,
              latest_dar.submission_date AS expiration_basis_date,
              closeouts.closeout_date,
              -- The database clock wrote the dates above, so the mapper tells whether access has
              -- lapsed as of the same clock
              NOW() AS as_of,
              approved_collections.approval_date,
              approved_collections.progress_report_approval_dates,
              latest_dar.reference_id,
              latest_dar.update_date,
              latest_dar.data ->> 'projectTitle' AS project_title,
              latest_dar.data ->> 'nonTechRus' AS non_tech_rus,
              latest_dar.data ->> 'rus' AS rus,
              -- The requester's institution, never their name: see the dataset-scoped query above
              COALESCE(i.institution_name, recorded_dar.institution_name) AS institution_name
          FROM dar_collection c
          INNER JOIN approved_collections ON c.collection_id = approved_collections.collection_id
          -- Source the summary from the most recently submitted DAR in the collection that itself
          -- qualified. Constraining to the study's datasets and to a grant/closeout here, rather
          -- than filtering after picking the collection-wide latest, keeps a collection whose
          -- newest DAR targets a different study from being dropped and keeps a pending
          -- submission from standing in for the grant.
          INNER JOIN (
              SELECT DISTINCT ON (dar.collection_id) dar.*
              FROM data_access_request dar
              INNER JOIN qualifying_dars q ON q.reference_id = dar.reference_id
              WHERE (LOWER(dar.data->>'status') != 'archived' OR dar.data->>'status' IS NULL)
              ORDER BY dar.collection_id, dar.submission_date DESC, dar.id DESC
          ) latest_dar ON latest_dar.collection_id = c.collection_id
          LEFT JOIN closeouts ON closeouts.collection_id = c.collection_id
          -- The earliest institution recorded in the collection, so a later progress report never
          -- moves the grant; the original submitter's current one if none was ever recorded
          LEFT JOIN (
              SELECT DISTINCT ON (dar.collection_id) dar.collection_id, dar.user_id,
                  dar.institution_id, dar.institution_name, dar.institution_snapshot_date
              FROM data_access_request dar
              INNER JOIN approved_collections ac ON ac.collection_id = dar.collection_id
              WHERE dar.submission_date IS NOT NULL
              ORDER BY dar.collection_id, dar.institution_snapshot_date IS NULL, dar.submission_date,
                  dar.id
          ) recorded_dar ON recorded_dar.collection_id = c.collection_id
          LEFT JOIN users u ON u.user_id = COALESCE(recorded_dar.user_id, latest_dar.user_id)
          LEFT JOIN institution i ON i.institution_id =
              CASE WHEN recorded_dar.institution_snapshot_date IS NOT NULL
                   THEN recorded_dar.institution_id ELSE u.institution_id END
          -- Newest first by the date the row carries, which is when access began. Ordering by
          -- the sourced DAR's own date instead would float an old grant to the top the moment it
          -- was renewed, and the cards would read out of order.
          ORDER BY approved_collections.first_submission DESC, c.dar_code
      """)
  List<DarMetricsSummary> findSummaryMetricApprovedDARsByStudyIdIncludesExpired(
      @Bind("studyId") Integer studyId);

  @UseRowReducer(DataAccessRequestReducer.class)
  @SqlQuery(
      """
      SELECT dar.id, dar.reference_id, dar.collection_id, dar.parent_id, dar.user_id,
        dar.create_date, dar.submission_date, dar.update_date, dar.data, dd.dataset_id,
        collection.dar_code, dar.era_commons_id, dar.admin_dar_notes,
        dar.approving_so_id, dar.approving_so_timestamp, dar.requires_so_approval
      FROM data_access_request dar
      INNER JOIN dar_dataset dd ON dd.reference_id = dar.reference_id
      INNER JOIN dataset d ON d.dataset_id = dd.dataset_id
      LEFT JOIN dar_collection collection ON collection.collection_id = dar.collection_id
      WHERE d.study_id = :studyId
        AND dar.parent_id IS NOT NULL
        AND dar.submission_date IS NOT NULL
        AND (LOWER(dar.data->>'status') != 'archived' OR dar.data->>'status' IS NULL)
      ORDER BY dar.submission_date DESC, dar.id DESC
      """)
  List<DataAccessRequest> findProgressReportsByStudyId(@Bind("studyId") Integer studyId);

  @UseRowReducer(DataAccessRequestReducer.class)
  @SqlQuery(
      """
      SELECT dar.id, dar.reference_id, dar.collection_id, dar.parent_id, dar.user_id,
        dar.create_date, dar.submission_date, dar.update_date, dar.data, dd.dataset_id,
        collection.dar_code, dar.era_commons_id, dar.admin_dar_notes,
        dar.approving_so_id, dar.approving_so_timestamp, dar.requires_so_approval
      FROM data_access_request dar
      INNER JOIN dar_dataset dd ON dd.reference_id = dar.reference_id
      LEFT JOIN dar_collection collection ON collection.collection_id = dar.collection_id
      WHERE dd.dataset_id = :datasetId
        AND dar.parent_id IS NOT NULL
        AND dar.submission_date IS NOT NULL
        AND (LOWER(dar.data->>'status') != 'archived' OR dar.data->>'status' IS NULL)
      ORDER BY dar.submission_date DESC, dar.id DESC
      """)
  List<DataAccessRequest> findProgressReportsByDatasetId(@Bind("datasetId") Integer datasetId);

  /**
   * This query finds dataset ids on dar-dataset combinations where the most recent vote is true.
   * This includes datasets that are a part of expired DARs, UNLIKE findApprovedDARsByDatasetId. The
   * query accomplishes this by creating a view that is a grouping of election reference ids and
   * LAST vote in the group of final votes for all data access elections. We need to group them due
   * to the case of multiple elections on a dar-dataset request. Election 1 may have been denied.
   * Election 2 may have been approved. Election 3 may have been denied again. When we partition
   * over the election reference ID and dataset ID, we'll get all final votes for that one
   * DAR-dataset pair; the reference ID must be part of the partition key so votes cast on other
   * DARs for the same dataset cannot influence this DAR's result. The `LAST_VALUE` function selects
   * the last result in the partition, which would be `FALSE` in the example above. Outside the
   * JOIN, we filter on groupings where the final vote value is `TRUE` so the denied election in the
   * example would be filtered out.
   *
   * @param darReferenceId The DARs reference UUID
   * @return Set of approved Dataset Ids for the list of DARs
   */
  @SqlQuery(
      """
      SELECT dd.dataset_id
      FROM data_access_request dar
      INNER JOIN dar_dataset dd ON dd.reference_id = dar.reference_id
      INNER JOIN (
        SELECT DISTINCT e.reference_id, e.dataset_id, LAST_VALUE(v.vote)
        OVER(
          PARTITION BY e.reference_id, e.dataset_id
            ORDER BY v.create_date
            RANGE BETWEEN
              UNBOUNDED PRECEDING AND
              UNBOUNDED FOLLOWING
        ) last_vote
        FROM election e
        INNER JOIN vote v ON e.election_id = v.election_id AND v.vote IS NOT NULL
        AND LOWER(e.election_type) = 'dataaccess'
        AND LOWER(v.type) IN ('final', 'radar_approve')) final_access_vote ON
          final_access_vote.reference_id = dar.reference_id AND
          final_access_vote.dataset_id = dd.dataset_id
      WHERE final_access_vote.last_vote = TRUE
        AND dar.reference_id = :darReferenceId
        -- A canceled DAR's approval doesn't count, even if elections were opened after the cancel.
        AND (LOWER(dar.data->>'status') NOT IN ('archived', 'canceled')
            OR dar.data->>'status' IS NULL)
        -- Exclude DARs that have a closeoutSupplement
        AND dar.collection_id NOT IN (
          SELECT DISTINCT collection_id
          FROM data_access_request
          WHERE submission_date IS NOT NULL AND parent_id IS NOT NULL
            AND data ->> 'closeoutSupplement' IS NOT NULL)
      """)
  Set<Integer> findDatasetApprovalsByDar(@Bind("darReferenceId") String darReferenceId);

  /**
   * This query finds submitted DARs based on a date range. This would be useful if we wanted to
   * send notifications for "expiring" DARs 30 days before expiration and again at 7 days.
   *
   * @param emailType - Type of email message associated with a DAR
   * @param interval - The POSTGRESQL time interval. This value will be subtracted from now()
   * @return List of submitted DARs within the date range provided.
   */
  @UseRowReducer(DataAccessRequestReducer.class)
  @SqlQuery(
      """
              SELECT dar.id, dar.reference_id, dar.collection_id, dar.parent_id,
                dar.user_id, dar.create_date, dar.submission_date, dar.update_date,
                data,
                dd.dataset_id, collection.dar_code, dar.era_commons_id, dar.admin_dar_notes,
                dar.approving_so_id, dar.approving_so_timestamp, dar.requires_so_approval
              FROM data_access_request dar
              LEFT JOIN dar_collection collection on collection.collection_id = dar.collection_id
              LEFT JOIN dar_dataset dd ON dd.reference_id = dar.reference_id
              LEFT OUTER JOIN email_entity email ON email.entity_reference_id = dar.reference_id AND email.email_type = :emailType
              WHERE dar.submission_date >= :notBefore
              AND (dar.submission_date < now() - :interval ::interval)
              AND (email.email_type IS NULL)

          """)
  List<DataAccessRequest> findAgedDARsByEmailTypeOlderThanInterval(
      @Bind("emailType") Integer emailType,
      @Bind("interval") String interval,
      @Bind("notBefore") Timestamp notBefore);

  /**
   * Find all draft/partial DataAccessRequests, sorted descending order
   *
   * @return List<DataAccessRequest>
   */
  @UseRowReducer(DataAccessRequestReducer.class)
  @SqlQuery(
      """
              SELECT dd.dataset_id, dar.id, dar.reference_id, dar.collection_id, dar.parent_id,
              dar.user_id, dar.create_date, dar.submission_date, dar.update_date,
              dar.data, collection.dar_code,
              dar.era_commons_id, dar.admin_dar_notes,
              dar.approving_so_id, dar.approving_so_timestamp, dar.requires_so_approval
              FROM data_access_request dar
              LEFT JOIN dar_collection collection on collection.collection_id = dar.collection_id
              LEFT JOIN dar_dataset dd on dd.reference_id = dar.reference_id
              WHERE dar.submission_date is null
                AND (LOWER(dar.data->>'status') != 'archived' OR dar.data->>'status' IS NULL)
              ORDER BY dar.update_date DESC
          """)
  List<DataAccessRequest> findAllDraftDataAccessRequests();

  /**
   * Find all draft/partial DataAccessRequests by user id, sorted descending order
   *
   * @return List<DataAccessRequest>
   */
  @UseRowReducer(DataAccessRequestReducer.class)
  @SqlQuery(
      """
              SELECT dd.dataset_id, dar.id, dar.reference_id, dar.collection_id, dar.parent_id,
              dar.user_id, dar.create_date, dar.submission_date, dar.update_date,
              dar.data, dar.requires_so_approval,
              collection.dar_code, dar.era_commons_id, dar.admin_dar_notes,
              dar.approving_so_id, dar.approving_so_timestamp
              FROM data_access_request dar
              LEFT JOIN dar_collection collection on collection.collection_id = dar.collection_id
              LEFT JOIN dar_dataset dd on dd.reference_id = dar.reference_id
              WHERE dar.submission_date is null
                AND (LOWER(dar.data->>'status') != 'archived' OR dar.data->>'status' IS NULL)
                AND dar.user_id = :userId
              ORDER BY dar.update_date DESC
          """)
  List<DataAccessRequest> findAllDraftsByUserId(@Bind("userId") Integer userId);

  /**
   * Find DataAccessRequest by reference id
   *
   * @param referenceId String
   * @return DataAccessRequest
   */
  @UseRowReducer(DataAccessRequestReducer.class)
  @SqlQuery(
      """
              SELECT dd.dataset_id, dar.id, dar.reference_id, dar.collection_id, dar.parent_id,
                dar.user_id, dar.create_date, dar.submission_date, dar.update_date,
                dar.data, dar.requires_so_approval,
                collection.dar_code, dar.era_commons_id, dar.admin_dar_notes,
                dar.approving_so_id, dar.approving_so_timestamp
              FROM data_access_request dar
              LEFT JOIN dar_collection collection on collection.collection_id = dar.collection_id
              LEFT JOIN dar_dataset dd on dd.reference_id = dar.reference_id
              WHERE dar.reference_id = :referenceId
                AND (LOWER(dar.data->>'status') != 'archived' OR dar.data->>'status' IS NULL)
          """)
  DataAccessRequest findByReferenceId(@Bind("referenceId") String referenceId);

  /**
   * Find DataAccessRequests by reference ids
   *
   * @param referenceIds List of Strings
   * @return List<DataAccessRequest>
   */
  @UseRowReducer(DataAccessRequestReducer.class)
  @SqlQuery(
      """
          SELECT dd.dataset_id, dar.id, dar.reference_id, dar.collection_id, dar.parent_id, dar.user_id, dar.create_date, dar.submission_date, dar.update_date,
            dar.data, collection.dar_code,
            dar.era_commons_id, dar.admin_dar_notes,
            dar.approving_so_id, dar.approving_so_timestamp, dar.requires_so_approval
          FROM data_access_request dar
          LEFT JOIN dar_collection collection on collection.collection_id = dar.collection_id
          LEFT JOIN dar_dataset dd on dd.reference_id = dar.reference_id
          WHERE dar.reference_id IN (<referenceIds>)
            AND (LOWER(dar.data->>'status') != 'archived' OR dar.data->>'status' IS NULL)
      """)
  List<DataAccessRequest> findByReferenceIds(
      @BindList(value = "referenceIds", onEmpty = EmptyHandling.NULL_STRING)
          List<String> referenceIds);

  /**
   * Update DataAccessRequest properties by reference id. The submission date does not change: to
   * submit a draft, call {@link #updateDraftToSubmittedForCollection} as well. The database writes
   * update_date with NOW().
   *
   * @param referenceId String
   * @param userId Integer User
   * @param data DataAccessRequestData DAR Properties
   * @param eraCommonsId The user's era commons id at the time of update
   */
  @RegisterArgumentFactory(JsonArgumentFactory.class)
  @SqlUpdate(
      """
          UPDATE data_access_request
          SET data = regexp_replace(:data, '\\\\u0000', '', 'g')::jsonb, user_id = :userId,
            update_date = NOW(), era_commons_id = :eraCommonsId
          WHERE reference_id = :referenceId
      """)
  void updateDataByReferenceId(
      @Bind("referenceId") String referenceId,
      @Bind("userId") Integer userId,
      @Bind("data") @Json DataAccessRequestData data,
      @Bind("eraCommonsId") String eraCommonsId);

  /**
   * Turns a DAR back into a draft with this data: clears submission_date and era_commons_id. Used
   * when a canceled collection is resubmitted. The database writes update_date with NOW().
   *
   * @param referenceId String
   * @param userId Integer User
   * @param data DataAccessRequestData DAR Properties
   */
  @RegisterArgumentFactory(JsonArgumentFactory.class)
  @SqlUpdate(
      """
          UPDATE data_access_request
          SET data = regexp_replace(:data, '\\\\u0000', '', 'g')::jsonb, user_id = :userId,
            submission_date = NULL, update_date = NOW(), era_commons_id = NULL
          WHERE reference_id = :referenceId
      """)
  void updateDataToDraftByReferenceId(
      @Bind("referenceId") String referenceId,
      @Bind("userId") Integer userId,
      @Bind("data") @Json DataAccessRequestData data);

  /**
   * Delete DataAccessRequest by reference id
   *
   * @param referenceId String
   */
  @SqlUpdate(
      """
        DELETE FROM data_access_request WHERE reference_id = :referenceId
    """)
  void deleteByReferenceId(@Bind("referenceId") String referenceId);

  /** Whether the DAR is canceled. Same test as DataAccessRequest.isCanceled. */
  @SqlQuery(
      """
      SELECT EXISTS (
          SELECT 1 FROM data_access_request
          WHERE reference_id = :referenceId AND LOWER(data->>'status') = 'canceled'
      )
      """)
  boolean isCanceled(@Bind("referenceId") String referenceId);

  @SqlUpdate(
      """
          UPDATE data_access_request
          SET data = jsonb_set(data, '{status}', '"Canceled"'::jsonb)
          WHERE reference_id IN (<referenceIds>)
      """)
  void cancelByReferenceIds(
      @BindList(value = "referenceIds", onEmpty = EmptyHandling.NULL_STRING)
          List<String> referenceIds);

  /**
   * Delete all DataAccessRequests with the given collection id
   *
   * @param collectionId Integer
   */
  @SqlUpdate(
      """
        DELETE FROM data_access_request WHERE collection_id = :collectionId
    """)
  void deleteByCollectionId(@Bind("collectionId") Integer collectionId);

  /**
   * Create new DataAccessRequest in draft status. The database writes create_date and update_date
   * with NOW().
   *
   * @param referenceId String
   * @param userId Integer User
   * @param data DataAccessRequestData DAR Properties
   */
  @RegisterArgumentFactory(JsonArgumentFactory.class)
  @SqlUpdate(
      """
          INSERT INTO data_access_request
            (reference_id, user_id, create_date, update_date, data)
          VALUES (:referenceId, :userId, NOW(),
            NOW(), regexp_replace(:data, '\\\\u0000', '', 'g')::jsonb)
      """)
  void insertDraftDataAccessRequest(
      @Bind("referenceId") String referenceId,
      @Bind("userId") Integer userId,
      @Bind("data") @Json DataAccessRequestData data);

  /**
   * Create new submitted DataAccessRequest. This version supersedes `insertV2`. The database writes
   * create_date, submission_date and update_date with NOW().
   *
   * @param collectionId Integer DarCollection
   * @param referenceId String
   * @param userId Integer User
   * @param data DataAccessRequestData DAR Properties
   */
  @RegisterArgumentFactory(JsonArgumentFactory.class)
  @SqlUpdate(
      """
          INSERT INTO data_access_request
            (collection_id, reference_id, user_id, create_date, submission_date, update_date, data, era_commons_id)
          VALUES (:collectionId, :referenceId, :userId, NOW(),
            NOW(), NOW(), regexp_replace(:data, '\\\\u0000', '', 'g')::jsonb, :eraCommonsId)
      """)
  @GetGeneratedKeys
  Integer insertDataAccessRequest(
      @Bind("collectionId") Integer collectionId,
      @Bind("referenceId") String referenceId,
      @Bind("userId") Integer userId,
      @Bind("data") @Json DataAccessRequestData data,
      @Bind("eraCommonsId") String eraCommonsId);

  /**
   * Create new Progress Report. The database writes create_date, submission_date and update_date
   * with NOW().
   *
   * @param parentId String Parent ID
   * @param collectionId Integer DarCollection
   * @param referenceId String
   * @param userId Integer User
   * @param data DataAccessRequestData DAR Properties
   */
  @RegisterArgumentFactory(JsonArgumentFactory.class)
  @SqlUpdate(
      """
          INSERT INTO data_access_request
            (parent_id, collection_id, reference_id, user_id, create_date, submission_date, update_date, data, era_commons_id)
          VALUES (:parentId, :collectionId, :referenceId, :userId, now(), now(), now(), regexp_replace(:data, '\\\\u0000', '', 'g')::jsonb, :eraCommonsId)
      """)
  @GetGeneratedKeys
  Integer insertProgressReport(
      @Bind("parentId") Integer parentId,
      @Bind("collectionId") Integer collectionId,
      @Bind("referenceId") String referenceId,
      @Bind("userId") Integer userId,
      @Bind("data") @Json DataAccessRequestData data,
      @Bind("eraCommonsId") String eraCommonsId);

  /**
   * Converts a Draft DataAccessRequest into a non-draft DataAccessRequest. Any signing official
   * approval on the draft is removed: a draft can't be approved, so one there predates the content
   * being submitted. requires_so_approval goes back to NULL (no requirement); the caller sets it
   * again when the submission needs it. The database writes submission_date with NOW().
   *
   * @param referenceId String
   */
  @SqlUpdate(
      """
          UPDATE data_access_request
            SET  submission_date = now(), collection_id = :collectionId,
                 approving_so_id = NULL, approving_so_timestamp = NULL,
                 requires_so_approval = NULL
          WHERE reference_id = :referenceId
       """)
  void updateDraftToSubmittedForCollection(
      @Bind("collectionId") Integer collectionId, @Bind("referenceId") String referenceId);

  @SqlUpdate(
      """
         UPDATE data_access_request
          SET data = jsonb_set ((data #>> '{}')::jsonb, '{status}', '"Archived"', true)
          WHERE reference_id IN (<referenceIds>)
      """)
  void archiveByReferenceIds(
      @BindList(value = "referenceIds", onEmpty = EmptyHandling.NULL_STRING)
          List<String> referenceIds);

  @SqlUpdate(
      """
        UPDATE data_access_request
          SET approving_so_id = :id, approving_so_timestamp = now()
        WHERE reference_id = :referenceId
    """)
  void updateDarApprovalSO(
      @Bind("id") Integer signingOfficialUserId, @Bind("referenceId") String referenceId);

  /**
   * Removes a signing official's approval, which applies only to the content they approved. The
   * requirement for one stays until the next submit works it out again.
   */
  @SqlUpdate(
      """
        UPDATE data_access_request
          SET approving_so_id = NULL, approving_so_timestamp = NULL
        WHERE reference_id = :referenceId
    """)
  void resetDarApprovalSO(@Bind("referenceId") String referenceId);

  @SqlUpdate(
      """
        UPDATE data_access_request
          SET requires_so_approval = :requiresSOApproval
        WHERE reference_id = :referenceId
        """)
  void updateRequiresSOApproval(
      @Bind("requiresSOApproval") boolean requiresSOApproval,
      @Bind("referenceId") String referenceId);

  /**
   * Snapshots the institution a submission was validated against onto the DAR; null if there is
   * none or it no longer exists.
   *
   * @param referenceId The DAR or progress report reference id
   * @param institutionId The submitter's institution id, as validated
   */
  @SqlUpdate(
      """
        UPDATE data_access_request
          SET (institution_id, institution_name) =
              (SELECT institution_id, institution_name FROM institution
                WHERE institution_id = :institutionId),
            institution_snapshot_date = now()
        WHERE reference_id = :referenceId
        """)
  void updateSubmissionInstitution(
      @Bind("referenceId") String referenceId, @Bind("institutionId") Integer institutionId);

  /**
   * Inserts into dar_dataset collection
   *
   * @param referenceId String
   * @param datasetId Integer
   */
  @SqlUpdate(
      """
          INSERT INTO dar_dataset (reference_id, dataset_id)
          VALUES (:referenceId, :datasetId)
          ON CONFLICT DO NOTHING
      """)
  void insertDARDatasetRelation(
      @Bind("referenceId") String referenceId, @Bind("datasetId") Integer datasetId);

  @SqlBatch(
      """
          INSERT INTO dar_dataset (reference_id, dataset_id)
          VALUES (:referenceId, :datasetId)
          ON CONFLICT DO NOTHING
      """)
  void insertAllDarDatasets(@BindBean List<DarDataset> darDatasets);

  /**
   * Delete rows which have the given reference id
   *
   * @param referenceId String
   */
  @SqlUpdate(
      """
          DELETE FROM dar_dataset WHERE reference_id = :referenceId
       """)
  void deleteDARDatasetRelationByReferenceId(@Bind("referenceId") String referenceId);

  /**
   * Returns all dataset_ids that match any of the referenceIds inside the "referenceIds" list
   *
   * @param referenceIds List<String>
   */
  @SqlQuery("SELECT distinct dataset_id FROM dar_dataset WHERE reference_id IN (<referenceIds>)")
  List<Integer> findAllDARDatasetRelations(
      @BindList(value = "referenceIds", onEmpty = EmptyHandling.NULL_STRING)
          List<String> referenceIds);
}
