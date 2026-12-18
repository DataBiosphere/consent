package org.broadinstitute.consent.http.service.search.parity;

import java.util.List;

/**
 * A request to replay the search pairs.
 *
 * @param pairs Pair ids, or ids ending in {@code *} for a prefix; null or empty means every pair
 * @param bindings The data of the environment that the catalog values stand for
 */
public record ReplayRequest(List<String> pairs, ParityBindings bindings) {

  public ReplayRequest {
    pairs = pairs == null ? List.of() : List.copyOf(pairs);
    bindings =
        bindings == null ? new ParityBindings(null, null, null, null, null, null, null) : bindings;
  }
}
