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
}
