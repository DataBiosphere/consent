package org.broadinstitute.consent.http.db;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.AssetFilterConditions;
import org.broadinstitute.consent.http.service.search.SearchAssetType;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * The totals of the {@code counts} view (docs/plans/typed-search-counts.md, section 2) over
 * datasets that the caller has already narrowed. The asset rows follow the rules of {@link
 * AssetFilterDAO#findAssetRows}, so each total equals the number of rows that query returns.
 */
public interface TypedCountsDAO {

  /**
   * @param studies The distinct studies of the study datasets
   * @param datasets The datasets that have a study, as the library and owned scopes require
   */
  record StudyDatasetCounts(long studies, long datasets) {}

  @RegisterConstructorMapper(StudyDatasetCounts.class)
  @SqlQuery(
      """
      SELECT
          (SELECT COUNT(DISTINCT d.study_id)
           FROM dataset d
           WHERE d.dataset_id = ANY(CAST(:studyDatasetIds AS int[]))) AS studies,
          (SELECT COUNT(*)
           FROM dataset d
           WHERE d.dataset_id = ANY(CAST(:datasetIds AS int[]))
             AND d.study_id IS NOT NULL) AS datasets
      """)
  StudyDatasetCounts countStudiesAndDatasets(
      @Bind("studyDatasetIds") List<Integer> studyDatasetIds,
      @Bind("datasetIds") List<Integer> datasetIds);

  record AssetRowCount(String list, long rowCount) {}

  /**
   * The asset rows of each type in the studies of the datasets. For each type, the filters of that
   * type are row filters and each other filter is a study filter, as in the {@code assets} view of
   * the type. A study gives its rows once, however many of its datasets are given.
   */
  default Map<SearchAssetType, Long> countAssetRows(
      List<Integer> datasetIds, List<AssetFilter> filters) {
    Map<String, Long> rows =
        countAssetRows(
                datasetIds,
                Arrays.stream(SearchAssetType.values()).map(SearchAssetType::sourceList).toList(),
                AssetFilterConditions.studyFilters(filters).json())
            .stream()
            .collect(Collectors.toMap(AssetRowCount::list, AssetRowCount::rowCount));
    Map<SearchAssetType, Long> totals = new EnumMap<>(SearchAssetType.class);
    for (SearchAssetType type : SearchAssetType.values()) {
      totals.put(type, rows.getOrDefault(type.sourceList(), 0L));
    }
    return totals;
  }

  @RegisterConstructorMapper(AssetRowCount.class)
  @SqlQuery(
      """
      WITH asset_filter AS MATERIALIZED (
          SELECT f.ordinality AS filter_id,
                 f.value ->> 'list' AS list,
                 CAST(f.value ->> 'path' AS jsonpath) AS path,
                 f.value ->> 'match' AS match,
                 ARRAY(SELECT jsonb_array_elements_text(f.value -> 'values')) AS match_values,
                 ARRAY(SELECT lower(fv.value) FROM jsonb_array_elements_text(f.value -> 'values') AS fv(value)) AS lower_values,
                 f.value ->> 'gte' AS gte,
                 f.value ->> 'lte' AS lte
          FROM jsonb_array_elements(CAST(:filters AS jsonb)) WITH ORDINALITY AS f(value, ordinality)
      ),
      -- Each use of sd.document decompresses it whole, so each CTE uses it once and keeps a small part.
      study_id_value AS MATERIALIZED (
          SELECT sd.dataset_id, sd.document #> '{study,studyId}' AS value
          FROM dataset_search_document sd
          WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
      ),
      study_dataset AS MATERIALIZED (
          SELECT study.study_id, min(s.dataset_id) AS dataset_id
          FROM study_id_value s
          CROSS JOIN LATERAL (
              SELECT CASE WHEN jsonb_typeof(s.value) = 'number' THEN (s.value)::numeric END AS number
          ) study_number
          CROSS JOIN LATERAL (
              SELECT CASE WHEN study_number.number = trunc(study_number.number)
                               AND study_number.number BETWEEN -2147483648 AND 2147483647
                          THEN study_number.number::int
                     END AS study_id
          ) study
          WHERE study.study_id IS NOT NULL
          GROUP BY study.study_id
      ),
      study_document AS MATERIALIZED (
          SELECT s.study_id, sd.document #> '{study,assets}' AS assets
          FROM study_dataset s
          JOIN dataset_search_document sd ON sd.dataset_id = s.dataset_id
      ),
      asset_row AS MATERIALIZED (
          SELECT s.study_id, list.name AS list, asset.ordinality - 1 AS position, asset.entry
          FROM study_document s
          CROSS JOIN unnest(CAST(:assetLists AS text[])) AS list(name)
          CROSS JOIN LATERAL (
              SELECT s.assets -> list.name AS entries
          ) source
          CROSS JOIN LATERAL jsonb_array_elements(
              CASE WHEN jsonb_typeof(source.entries) = 'array' THEN source.entries ELSE '[]'::jsonb END
          ) WITH ORDINALITY AS asset(entry, ordinality)
          CROSS JOIN LATERAL (
              SELECT asset.entry -> CASE list.name
                                        WHEN 'models' THEN 'modelId'
                                        WHEN 'workspaces' THEN 'workspaceId'
                                        WHEN 'biospecimens' THEN 'biospecimenId'
                                    END AS value
          ) id
          CROSS JOIN LATERAL (
              SELECT CASE WHEN jsonb_typeof(id.value) = 'number' THEN (id.value)::numeric END AS number
          ) id_number
          WHERE jsonb_typeof(asset.entry) = 'object'
            AND (
                list.name NOT IN ('models', 'workspaces', 'biospecimens')
                OR (id_number.number = trunc(id_number.number)
                    AND id_number.number BETWEEN 1 AND 2147483647)
            )
      ),
      field_value AS MATERIALIZED (
          SELECT r.study_id, r.list, r.position, af.filter_id, v.text, lower(v.text) AS lower_text, v.raw, v.number, d.date
          FROM asset_row r
          JOIN asset_filter af ON af.list = r.list
          CROSS JOIN LATERAL jsonb_path_query(r.entry, af.path, '{}', true) AS field(value)
          CROSS JOIN LATERAL (
              SELECT
                  CASE WHEN jsonb_typeof(field.value) = 'string'
                       THEN regexp_replace(field.value #>> '{}', '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g')
                  END AS text,
                  CASE WHEN jsonb_typeof(field.value) = 'string' THEN field.value #>> '{}' END AS raw,
                  CASE WHEN jsonb_typeof(field.value) = 'number' THEN (field.value)::numeric END AS number
          ) v
          CROSS JOIN LATERAL (
              SELECT CASE WHEN v.text ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$' AND pg_input_is_valid(v.text, 'date')
                          THEN v.text::date
                     END AS date
          ) d
      ),
      row_hit AS MATERIALIZED (
          SELECT DISTINCT fv.study_id, fv.list, fv.position, fv.filter_id
          FROM field_value fv
          JOIN asset_filter af ON af.filter_id = fv.filter_id
          WHERE CASE af.match
              WHEN 'contains' THEN EXISTS (
                  SELECT 1 FROM unnest(af.lower_values) AS lv(value) WHERE strpos(fv.lower_text, lv.value) > 0
              )
              WHEN 'oneOf' THEN fv.text = ANY(af.match_values)
              WHEN 'exact' THEN fv.raw = ANY(af.match_values)
              WHEN 'number' THEN fv.number >= coalesce(CAST(af.gte AS numeric), fv.number)
                             AND fv.number <= coalesce(CAST(af.lte AS numeric), fv.number)
              WHEN 'date' THEN fv.date >= coalesce(CAST(af.gte AS date), fv.date)
                           AND fv.date <= coalesce(CAST(af.lte AS date), fv.date)
          END
      ),
      row_hit_count AS (
          SELECT study_id, list, position, count(*) AS hits
          FROM row_hit
          GROUP BY study_id, list, position
      ),
      study_list_hit_count AS (
          SELECT study_id, list, count(DISTINCT filter_id) AS hits
          FROM row_hit
          GROUP BY study_id, list
      ),
      study_hit_count AS (
          SELECT study_id, sum(hits) AS hits
          FROM study_list_hit_count
          GROUP BY study_id
      )
      SELECT r.list, count(*) AS row_count
      FROM asset_row r
      LEFT JOIN row_hit_count row_hit
          ON row_hit.study_id = r.study_id AND row_hit.list = r.list AND row_hit.position = r.position
      LEFT JOIN study_list_hit_count own_list
          ON own_list.study_id = r.study_id AND own_list.list = r.list
      LEFT JOIN study_hit_count study_hit ON study_hit.study_id = r.study_id
      WHERE coalesce(row_hit.hits, 0) + coalesce(study_hit.hits, 0) - coalesce(own_list.hits, 0)
            = (SELECT count(*) FROM asset_filter)
      GROUP BY r.list
      """)
  List<AssetRowCount> countAssetRows(
      @Bind("datasetIds") List<Integer> datasetIds,
      @Bind("assetLists") List<String> assetLists,
      @Bind("filters") String filters);
}
