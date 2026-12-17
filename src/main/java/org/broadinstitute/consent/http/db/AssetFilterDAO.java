package org.broadinstitute.consent.http.db;

import java.util.List;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.AssetFilterConditions;
import org.broadinstitute.consent.http.service.search.SearchAssetType;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * The asset filters of a search over the study asset lists of {@code dataset_search_document}:
 * docs/plans/typed-search-assets-registry.md, section 4. An entry is an asset only if it is a row
 * of its type (section 1): an object, and for a model, workspace, or biospecimen one with a record
 * id from 1 to 2147483647. Text is trimmed as Java's {@code String.trim} does, dates included; a
 * date that is not a valid YYYY-MM-DD after the trim matches no range.
 *
 * <p>A document stands for its dataset's study only while its {@code study.studyId} is the
 * dataset's {@code study_id}, and a study's assets come from the lowest such dataset id.
 *
 * <p>Each query reads the study assets of every dataset id it is given, so a caller must leave out
 * the datasets whose row class reads no asset field ({@code DatasetRowClass.reads}): those shown
 * only by the dataset creator or the submitted DAR grant.
 */
public interface AssetFilterDAO {

  /**
   * The datasets whose study passes every asset filter, as a study filter, in id order. Two filters
   * can match two different assets of the study.
   */
  default List<Integer> findDatasetIdsWithMatchingAssets(
      List<Integer> datasetIds, List<AssetFilter> filters) {
    return findDatasetIdsWithMatchingAssets(
        datasetIds, AssetFilterConditions.studyFilters(filters).json());
  }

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
          SELECT d.study_id, min(s.dataset_id) AS dataset_id
          FROM study_id_value s
          JOIN dataset d ON d.dataset_id = s.dataset_id
          WHERE s.value = to_jsonb(d.study_id)
          GROUP BY d.study_id
      ),
      study_assets AS MATERIALIZED (
          SELECT s.study_id, sd.document #> '{study,assets}' AS assets
          FROM study_dataset s
          JOIN dataset_search_document sd ON sd.dataset_id = s.dataset_id
      ),
      field_value AS MATERIALIZED (
          SELECT s.study_id, af.filter_id, v.text, lower(v.text) AS lower_text, v.raw, v.number, d.date
          FROM study_assets s
          CROSS JOIN asset_filter af
          CROSS JOIN LATERAL jsonb_array_elements(
              CASE WHEN jsonb_typeof(s.assets -> af.list) = 'array' THEN s.assets -> af.list ELSE '[]'::jsonb END
          ) AS asset(entry)
          CROSS JOIN LATERAL (
              SELECT asset.entry -> CASE af.list
                                        WHEN 'models' THEN 'modelId'
                                        WHEN 'workspaces' THEN 'workspaceId'
                                        WHEN 'biospecimens' THEN 'biospecimenId'
                                    END AS value
          ) id
          CROSS JOIN LATERAL (
              SELECT CASE WHEN jsonb_typeof(id.value) = 'number' THEN (id.value)::numeric END AS number
          ) id_number
          CROSS JOIN LATERAL jsonb_path_query(asset.entry, af.path, '{}', true) AS field(value)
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
          WHERE jsonb_typeof(asset.entry) = 'object'
            AND (
                af.list NOT IN ('models', 'workspaces', 'biospecimens')
                OR (id_number.number = trunc(id_number.number)
                    AND id_number.number BETWEEN 1 AND 2147483647)
            )
      ),
      passing_assets AS (
          SELECT matched.study_id
          FROM (
              SELECT DISTINCT fv.study_id, fv.filter_id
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
          ) matched
          GROUP BY matched.study_id
          HAVING count(*) = (SELECT count(*) FROM asset_filter)
      )
      SELECT s.dataset_id
      FROM study_id_value s
      JOIN dataset d ON d.dataset_id = s.dataset_id
      WHERE NOT EXISTS (SELECT 1 FROM asset_filter)
         OR d.study_id IN (SELECT p.study_id FROM passing_assets p)
      ORDER BY s.dataset_id
      """)
  List<Integer> findDatasetIdsWithMatchingAssets(
      @Bind("datasetIds") List<Integer> datasetIds, @Bind("filters") String filters);

  /**
   * One asset row of a result.
   *
   * @param datasetId The dataset whose document holds the row's study
   * @param position The position of the entry in its asset list, from 0
   */
  record AssetRowMatch(int studyId, int datasetId, int position, String assetKey) {}

  /**
   * The rows of the asset type in the studies of the datasets, in {@code studyId} then {@code
   * assetKey} order. Each row matches every filter of its type, and its study passes each filter of
   * another type as a study filter.
   */
  default List<AssetRowMatch> findAssetRows(
      List<Integer> datasetIds, SearchAssetType assetType, List<AssetFilter> filters) {
    return findAssetRows(
        datasetIds,
        assetType.sourceList(),
        AssetFilterConditions.rowFilters(filters, assetType).json());
  }

  @RegisterConstructorMapper(AssetRowMatch.class)
  @SqlQuery(
      """
      WITH asset_filter AS MATERIALIZED (
          SELECT f.ordinality AS filter_id,
                 f.value ->> 'list' AS list,
                 CAST(f.value ->> 'path' AS jsonpath) AS path,
                 f.value ->> 'match' AS match,
                 CAST(f.value ->> 'row' AS boolean) AS row_filter,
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
          SELECT d.study_id, min(s.dataset_id) AS dataset_id
          FROM study_id_value s
          JOIN dataset d ON d.dataset_id = s.dataset_id
          WHERE s.value = to_jsonb(d.study_id)
          GROUP BY d.study_id
      ),
      asset_row AS (
          SELECT s.study_id, s.dataset_id, list.name AS list, asset.ordinality - 1 AS position,
                 asset.entry, record.id AS record_id
          FROM study_dataset s
          JOIN dataset_search_document sd ON sd.dataset_id = s.dataset_id
          CROSS JOIN LATERAL (
              SELECT sd.document #> '{study,assets}' AS assets OFFSET 0
          ) study
          CROSS JOIN (
              SELECT CAST(:assetList AS text)
              UNION
              SELECT af.list FROM asset_filter af
          ) AS list(name)
          CROSS JOIN LATERAL (
              SELECT study.assets -> list.name AS entries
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
          CROSS JOIN LATERAL (
              SELECT CASE WHEN id_number.number = trunc(id_number.number)
                               AND id_number.number BETWEEN 1 AND 2147483647
                          THEN id_number.number::int
                     END AS id
          ) record
          WHERE jsonb_typeof(asset.entry) = 'object'
            AND (list.name NOT IN ('models', 'workspaces', 'biospecimens') OR record.id IS NOT NULL)
      ),
      field_value AS MATERIALIZED (
          SELECT r.study_id, r.position, af.filter_id, v.text, lower(v.text) AS lower_text, v.raw, v.number, d.date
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
      filter_hit AS (
          SELECT DISTINCT fv.study_id,
                 CASE WHEN af.row_filter THEN fv.position END AS position,
                 fv.filter_id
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
      filter_count AS MATERIALIZED (
          SELECT count(*) FILTER (WHERE af.row_filter IS NOT TRUE) AS study_filters,
                 count(*) FILTER (WHERE af.row_filter IS TRUE) AS row_filters
          FROM asset_filter af
      ),
      hit_count AS MATERIALIZED (
          SELECT study_id, position, count(*) AS hits
          FROM filter_hit
          GROUP BY study_id, position
      )
      -- Hashed IN subqueries rather than joins: a generic plan estimates one asset row and nests loops over hit_count.
      SELECT r.study_id, r.dataset_id, r.position,
             CASE WHEN r.record_id IS NOT NULL THEN 'id:' || r.record_id ELSE 'pos:' || r.position END AS asset_key
      FROM asset_row r
      CROSS JOIN filter_count fc
      WHERE r.list = :assetList
        AND (fc.study_filters = 0
             OR (r.study_id IN (
                     SELECT h.study_id FROM hit_count h, filter_count c
                     WHERE h.position IS NULL AND h.hits = c.study_filters
                 )) IS TRUE)
        AND (fc.row_filters = 0
             OR ((r.study_id, r.position) IN (
                     SELECT h.study_id, h.position FROM hit_count h, filter_count c
                     WHERE h.position IS NOT NULL AND h.hits = c.row_filters
                 )) IS TRUE)
      ORDER BY r.study_id, coalesce(r.record_id, r.position)
      """)
  List<AssetRowMatch> findAssetRows(
      @Bind("datasetIds") List<Integer> datasetIds,
      @Bind("assetList") String assetList,
      @Bind("filters") String filters);
}
