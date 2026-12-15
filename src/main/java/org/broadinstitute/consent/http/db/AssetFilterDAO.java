package org.broadinstitute.consent.http.db;

import java.util.List;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.AssetFilterConditions;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * The asset filters of a search over the study asset lists of {@code dataset_search_document}:
 * docs/plans/typed-search-assets-registry.md, section 4. An entry is an asset only if it is a row
 * of its type (section 1): an object, and for a model, workspace, or biospecimen one with a record
 * id from 1 to 2147483647. Text is trimmed as Java's {@code String.trim} does; a date that is not a
 * valid YYYY-MM-DD matches no range.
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
}
