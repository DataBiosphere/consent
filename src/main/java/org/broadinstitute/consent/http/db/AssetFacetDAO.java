package org.broadinstitute.consent.http.db;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.service.search.AssetFacetFields;
import org.broadinstitute.consent.http.service.search.AssetFilter;
import org.broadinstitute.consent.http.service.search.AssetFilterConditions;
import org.broadinstitute.consent.http.service.search.SearchAssetType;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.FacetBucket;
import org.jdbi.v3.sqlobject.config.RegisterConstructorMapper;
import org.jdbi.v3.sqlobject.customizer.Bind;
import org.jdbi.v3.sqlobject.statement.SqlQuery;

/**
 * The facets of the {@code assets} view: the option corpus of a tab (typed search contract,
 * sections 2 and 7). The rows are those of {@link AssetFilterDAO#findAssetRows} for the same
 * datasets and filters, so the caller must leave out the same datasets.
 *
 * <p>A bucket counts the rows with its value. A value is trimmed and a blank one is in no bucket; a
 * row counts once in each bucket of the values of a list field. An access bucket holds only a
 * stored value that the row shows. The buckets of a facet are by count descending, then by value in
 * byte order, and at most the size of the facet.
 */
public interface AssetFacetDAO {

  record FacetBucketRow(String facetKey, String value, long bucketCount) {}

  /** The buckets of each facet, in the order of the request; a facet without a row has none. */
  default Map<String, List<FacetBucket>> findAssetFacets(
      List<Integer> datasetIds,
      SearchAssetType assetType,
      List<AssetFilter> filters,
      List<TypedSearchRequest.Facet> facets) {
    Map<String, List<FacetBucket>> buckets = new LinkedHashMap<>();
    facets.forEach(facet -> buckets.put(facet.key().key(), new ArrayList<>()));
    if (facets.isEmpty()) {
      return buckets;
    }
    for (FacetBucketRow row :
        findAssetFacets(
            datasetIds,
            assetType.sourceList(),
            AssetFilterConditions.rowFilters(filters, assetType).json(),
            AssetFacetFields.of(facets, assetType).json())) {
      buckets.get(row.facetKey()).add(new FacetBucket(row.value(), row.bucketCount()));
    }
    buckets.replaceAll((key, list) -> List.copyOf(list));
    return buckets;
  }

  @RegisterConstructorMapper(FacetBucketRow.class)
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
      asset_facet AS MATERIALIZED (
          SELECT f.value ->> 'key' AS facet_key,
                 CAST(f.value ->> 'path' AS jsonpath) AS path,
                 CAST(f.value ->> 'size' AS int) AS size,
                 CASE WHEN jsonb_typeof(f.value -> 'only') = 'array'
                      THEN ARRAY(SELECT jsonb_array_elements_text(f.value -> 'only'))
                 END AS only_values
          FROM jsonb_array_elements(CAST(:facets AS jsonb)) AS f(value)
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
      study_document AS MATERIALIZED (
          SELECT s.study_id, sd.document #> '{study,assets}' AS assets
          FROM study_dataset s
          JOIN dataset_search_document sd ON sd.dataset_id = s.dataset_id
      ),
      asset_row AS (
          SELECT s.study_id, list.name AS list, asset.ordinality - 1 AS position, asset.entry
          FROM study_document s
          CROSS JOIN (
              SELECT CAST(:assetList AS text)
              UNION
              SELECT af.list FROM asset_filter af
          ) AS list(name)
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
      ),
      -- Hashed IN subqueries rather than joins: a generic plan estimates one asset row and nests loops over hit_count.
      result_row AS MATERIALIZED (
          SELECT r.study_id, r.position, r.entry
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
      ),
      facet_value AS (
          SELECT DISTINCT fa.facet_key, r.study_id, r.position, v.text
          FROM result_row r
          CROSS JOIN asset_facet fa
          CROSS JOIN LATERAL jsonb_path_query(r.entry, fa.path, '{}', true) AS field(value)
          CROSS JOIN LATERAL (
              SELECT regexp_replace(field.value #>> '{}', '^[\\x01-\\x20]+|[\\x01-\\x20]+$', '', 'g') AS text
          ) v
          WHERE jsonb_typeof(field.value) = 'string'
            AND v.text <> ''
            AND (fa.only_values IS NULL OR field.value #>> '{}' = ANY(fa.only_values))
      ),
      bucket AS (
          SELECT fv.facet_key, fv.text AS value, count(*) AS bucket_count,
                 row_number() OVER (
                     PARTITION BY fv.facet_key ORDER BY count(*) DESC, fv.text COLLATE "C"
                 ) AS rank
          FROM facet_value fv
          GROUP BY fv.facet_key, fv.text
      )
      SELECT b.facet_key, b.value, b.bucket_count
      FROM bucket b
      JOIN asset_facet fa ON fa.facet_key = b.facet_key
      WHERE b.rank <= fa.size
      ORDER BY b.facet_key, b.rank
      """)
  List<FacetBucketRow> findAssetFacets(
      @Bind("datasetIds") List<Integer> datasetIds,
      @Bind("assetList") String assetList,
      @Bind("filters") String filters,
      @Bind("facets") String facets);
}
