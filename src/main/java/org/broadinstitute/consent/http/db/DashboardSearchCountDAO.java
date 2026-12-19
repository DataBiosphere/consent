package org.broadinstitute.consent.http.db;

import java.util.List;
import org.broadinstitute.consent.http.models.DashboardSummary.InstitutionLibrary;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/** Dashboard totals over datasets that have a study. */
public interface DashboardSearchCountDAO {

  /**
   * Counts the datasets, and the studies and assets of the datasets whose study is visible. Each
   * study's assets come from one of its search documents, as the index aggregation reads, and only
   * from a document whose study is still the dataset's study.
   */
  @RegisterConstructorMapper(DashboardSearchCounts.class)
  @SqlQuery(
      """
      WITH datasets AS (
          SELECT d.dataset_id, d.study_id
          FROM dataset d
          WHERE d.dataset_id = ANY(CAST(:datasetIds AS int[]))
            AND d.study_id IS NOT NULL
      ), study_datasets AS (
          SELECT ds.dataset_id, ds.study_id
          FROM datasets ds
          WHERE ds.dataset_id = ANY(CAST(:studyDatasetIds AS int[]))
      ), study_assets AS (
          SELECT DISTINCT ON (ds.study_id) sd.document -> 'study' -> 'assets' AS assets
          FROM study_datasets ds
          JOIN dataset_search_document sd ON sd.dataset_id = ds.dataset_id
          WHERE sd.document -> 'study' -> 'studyId' = to_jsonb(ds.study_id)
          ORDER BY ds.study_id, ds.dataset_id
      )
      SELECT
          (SELECT COUNT(DISTINCT study_id) FROM study_datasets) AS studies,
          (SELECT COUNT(*) FROM datasets) AS datasets,
          COALESCE(SUM(CASE WHEN jsonb_typeof(assets -> 'models') = 'array'
                            THEN jsonb_array_length(assets -> 'models') END), 0) AS models,
          COALESCE(SUM(CASE WHEN jsonb_typeof(assets -> 'workspaces') = 'array'
                            THEN jsonb_array_length(assets -> 'workspaces') END), 0) AS workspaces,
          COALESCE(SUM(CASE WHEN jsonb_typeof(assets -> 'clinicalTrials') = 'array'
                            THEN jsonb_array_length(assets -> 'clinicalTrials') END), 0) AS clinical_trials,
          COALESCE(SUM(CASE WHEN jsonb_typeof(assets -> 'biospecimens') = 'array'
                            THEN jsonb_array_length(assets -> 'biospecimens') END), 0) AS biospecimens,
          COALESCE(SUM(CASE WHEN jsonb_typeof(assets -> 'publications') = 'array'
                            THEN jsonb_array_length(assets -> 'publications') END), 0) AS publications,
          COALESCE(SUM(CASE WHEN jsonb_typeof(assets -> 'presentations') = 'array'
                            THEN jsonb_array_length(assets -> 'presentations') END), 0) AS presentations,
          COALESCE(SUM(CASE WHEN jsonb_typeof(assets -> 'intellectualProperties') = 'array'
                            THEN jsonb_array_length(assets -> 'intellectualProperties') END), 0)
              AS intellectual_properties
      FROM study_assets
      """)
  DashboardSearchCounts countDatasets(
      @Bind("datasetIds") List<Integer> datasetIds,
      @Bind("studyDatasetIds") List<Integer> studyDatasetIds);

  @SqlQuery(
      """
      SELECT COUNT(*)
      FROM dataset d
      WHERE d.dataset_id = ANY(CAST(:datasetIds AS int[]))
        AND d.study_id IS NOT NULL
      """)
  long countDatasetsWithStudy(@Bind("datasetIds") List<Integer> datasetIds);

  /** Each dataset, with or without a study, and the studies of those that have one. */
  @RegisterConstructorMapper(InstitutionLibrary.class)
  @SqlQuery(
      """
      SELECT COUNT(*) AS datasets, COUNT(DISTINCT d.study_id) AS studies
      FROM dataset d
      WHERE d.dataset_id = ANY(CAST(:datasetIds AS int[]))
      """)
  InstitutionLibrary countInstitutionLibrary(@Bind("datasetIds") List<Integer> datasetIds);

  record DashboardSearchCounts(
      long studies,
      long datasets,
      long models,
      long workspaces,
      long clinicalTrials,
      long biospecimens,
      long publications,
      long presentations,
      long intellectualProperties) {

    /** The total that My Data Submissions shows: studies, datasets and seven asset types. */
    public long submissionTotal() {
      return studies
          + datasets
          + models
          + workspaces
          + clinicalTrials
          + biospecimens
          + publications
          + presentations
          + intellectualProperties;
    }
  }
}
