package org.broadinstitute.consent.http.service.search;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.util.List;
import java.util.Objects;

/**
 * The facets of an {@code assets} request as the fields that {@code AssetFacetDAO} buckets, in JSON
 * (docs/plans/typed-search-assets-registry.md, section 5). Each field has the {@code key}, the
 * {@code list} and {@code path} that the filter of the key reads, the {@code size}, and for an
 * access key {@code only}: the stored values that a row shows.
 */
public record AssetFacetFields(String json) {

  /**
   * @throws IllegalArgumentException for a key that is not a facet key of the asset type
   */
  public static AssetFacetFields of(List<TypedSearchRequest.Facet> facets, SearchAssetType type) {
    Objects.requireNonNull(type);
    JsonArray fields = new JsonArray();
    for (TypedSearchRequest.Facet facet : facets) {
      if (!(facet.key() instanceof AssetFilterKey key)
          || !key.rowFilterOf(type)
          || !key.operations().contains(SearchOperation.FACET)) {
        throw new IllegalArgumentException(
            "Not a facet key of %s: %s".formatted(type.typeName(), facet.key().key()));
      }
      if (facet.size() < 1) {
        throw new IllegalArgumentException("A facet needs a size of 1 or more: " + key.key());
      }
      JsonObject field = new JsonObject();
      field.addProperty("key", key.key());
      field.addProperty("list", type.sourceList());
      field.addProperty("path", AssetFilterConditions.jsonPath(key, key.paths().getFirst()));
      field.addProperty("size", facet.size());
      if (AssetFilterConditions.ACCESS_KEYS.contains(key)) {
        JsonArray only = new JsonArray();
        AssetFilterConditions.ACCESS_VALUES.stream().sorted().forEach(only::add);
        field.add("only", only);
      }
      fields.add(field);
    }
    return new AssetFacetFields(fields.toString());
  }
}
