package org.broadinstitute.consent.http.db;

import java.util.List;

/**
 * The facets of {@link TypedDatasetFilterDAO#countFacets}. For each facet key: the matching
 * datasets that the facet reads, and the most buckets to return. A facet that the request does not
 * name has no datasets and a size of 0.
 */
public record TypedDatasetFacetQuery(
    List<Integer> accessManagementDatasetIds,
    int accessManagementSize,
    List<Integer> dataUseDatasetIds,
    int dataUseSize,
    List<Integer> dataUseModifiersDatasetIds,
    int dataUseModifiersSize,
    List<Integer> dataTypeDatasetIds,
    int dataTypeSize,
    List<Integer> dacDatasetIds,
    int dacSize) {}
