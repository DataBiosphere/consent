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
      WITH asset_filter AS (
          SELECT f.value AS filter
          FROM jsonb_array_elements(CAST(:filters AS jsonb)) AS f(value)
      )
      SELECT sd.dataset_id
      FROM dataset_search_document sd
      WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
        AND NOT EXISTS (
            SELECT 1
            FROM asset_filter af
            CROSS JOIN LATERAL (
                SELECT sd.document #> ARRAY['study', 'assets', af.filter ->> 'list'] AS entries
            ) list
            WHERE NOT EXISTS (
                SELECT 1
                FROM jsonb_array_elements(
                    CASE WHEN jsonb_typeof(list.entries) = 'array' THEN list.entries ELSE '[]'::jsonb END
                ) AS asset(entry)
                CROSS JOIN LATERAL (
                    SELECT asset.entry -> CASE af.filter ->> 'list'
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
                      af.filter ->> 'list' NOT IN ('models', 'workspaces', 'biospecimens')
                      OR (id_number.number = trunc(id_number.number)
                          AND id_number.number BETWEEN 1 AND 2147483647)
                  )
                  AND EXISTS (
                      SELECT 1
                      FROM jsonb_path_query(asset.entry, CAST(af.filter ->> 'path' AS jsonpath), '{}', true) AS field(value)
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
                      WHERE CASE af.filter ->> 'match'
                          WHEN 'contains' THEN EXISTS (
                              SELECT 1
                              FROM jsonb_array_elements_text(af.filter -> 'values') AS fv(value)
                              WHERE strpos(lower(v.text), lower(fv.value)) > 0
                          )
                          WHEN 'oneOf' THEN v.text IN (SELECT jsonb_array_elements_text(af.filter -> 'values'))
                          WHEN 'exact' THEN v.raw IN (SELECT jsonb_array_elements_text(af.filter -> 'values'))
                          WHEN 'number' THEN v.number >= coalesce(CAST(af.filter ->> 'gte' AS numeric), v.number)
                                         AND v.number <= coalesce(CAST(af.filter ->> 'lte' AS numeric), v.number)
                          WHEN 'date' THEN d.date >= coalesce(CAST(af.filter ->> 'gte' AS date), d.date)
                                       AND d.date <= coalesce(CAST(af.filter ->> 'lte' AS date), d.date)
                      END
                  )
            )
        )
      ORDER BY sd.dataset_id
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
      WITH asset_filter AS (
          SELECT f.ordinality AS filter_id, f.value AS filter
          FROM jsonb_array_elements(CAST(:filters AS jsonb)) WITH ORDINALITY AS f(value, ordinality)
      ),
      study_document AS (
          SELECT DISTINCT ON (study.study_id) study.study_id, sd.dataset_id, sd.document
          FROM dataset_search_document sd
          CROSS JOIN LATERAL (
              SELECT CASE WHEN jsonb_typeof(sd.document #> '{study,studyId}') = 'number'
                          THEN (sd.document #> '{study,studyId}')::numeric
                     END AS number
          ) study_number
          CROSS JOIN LATERAL (
              SELECT CASE WHEN study_number.number = trunc(study_number.number)
                               AND study_number.number BETWEEN -2147483648 AND 2147483647
                          THEN study_number.number::int
                     END AS study_id
          ) study
          WHERE sd.dataset_id = ANY(CAST(:datasetIds AS int[]))
            AND study.study_id IS NOT NULL
          ORDER BY study.study_id, sd.dataset_id
      ),
      asset_row AS (
          SELECT s.study_id, s.dataset_id, list.name AS list, asset.ordinality - 1 AS position,
                 asset.entry, record.id AS record_id
          FROM study_document s
          CROSS JOIN (
              SELECT CAST(:assetList AS text)
              UNION
              SELECT af.filter ->> 'list' FROM asset_filter af
          ) AS list(name)
          CROSS JOIN LATERAL (
              SELECT s.document #> ARRAY['study', 'assets', list.name] AS entries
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
      row_match AS (
          SELECT r.study_id, r.position, af.filter_id
          FROM asset_row r
          JOIN asset_filter af ON af.filter ->> 'list' = r.list
          WHERE EXISTS (
              SELECT 1
              FROM jsonb_path_query(r.entry, CAST(af.filter ->> 'path' AS jsonpath), '{}', true) AS field(value)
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
              WHERE CASE af.filter ->> 'match'
                  WHEN 'contains' THEN EXISTS (
                      SELECT 1
                      FROM jsonb_array_elements_text(af.filter -> 'values') AS fv(value)
                      WHERE strpos(lower(v.text), lower(fv.value)) > 0
                  )
                  WHEN 'oneOf' THEN v.text IN (SELECT jsonb_array_elements_text(af.filter -> 'values'))
                  WHEN 'exact' THEN v.raw IN (SELECT jsonb_array_elements_text(af.filter -> 'values'))
                  WHEN 'number' THEN v.number >= coalesce(CAST(af.filter ->> 'gte' AS numeric), v.number)
                                 AND v.number <= coalesce(CAST(af.filter ->> 'lte' AS numeric), v.number)
                  WHEN 'date' THEN d.date >= coalesce(CAST(af.filter ->> 'gte' AS date), d.date)
                               AND d.date <= coalesce(CAST(af.filter ->> 'lte' AS date), d.date)
              END
          )
      ),
      filter_hit AS (
          SELECT DISTINCT m.study_id,
                 CASE WHEN CAST(af.filter ->> 'row' AS boolean) THEN m.position END AS position,
                 m.filter_id
          FROM row_match m
          JOIN asset_filter af ON af.filter_id = m.filter_id
      ),
      hit_count AS (
          SELECT study_id, position, count(*) AS hits
          FROM filter_hit
          GROUP BY study_id, position
      )
      SELECT r.study_id, r.dataset_id, r.position,
             CASE WHEN r.record_id IS NOT NULL THEN 'id:' || r.record_id ELSE 'pos:' || r.position END AS asset_key
      FROM asset_row r
      LEFT JOIN hit_count study_hit ON study_hit.study_id = r.study_id AND study_hit.position IS NULL
      LEFT JOIN hit_count row_hit ON row_hit.study_id = r.study_id AND row_hit.position = r.position
      WHERE r.list = :assetList
        AND coalesce(study_hit.hits, 0) + coalesce(row_hit.hits, 0) = (SELECT count(*) FROM asset_filter)
      ORDER BY r.study_id, coalesce(r.record_id, r.position)
      """)
  List<AssetRowMatch> findAssetRows(
      @Bind("datasetIds") List<Integer> datasetIds,
      @Bind("assetList") String assetList,
      @Bind("filters") String filters);
}
