package org.broadinstitute.consent.http.models;

import java.util.List;

/**
 * One page of a search row rebuild.
 *
 * @param rebuilt how many rows it built again
 * @param skipped datasets listed as published that were removed or deleted before their lock
 * @param failed datasets whose rebuild rolled back; the run went on without them
 * @param nextAfterDatasetId the {@code afterDatasetId} of the next page, or null on the last page
 */
public record SearchRowRebuild(
    int rebuilt, List<Integer> skipped, List<Failure> failed, Integer nextAfterDatasetId) {

  public record Failure(int datasetId, int status, String message) {}
}
