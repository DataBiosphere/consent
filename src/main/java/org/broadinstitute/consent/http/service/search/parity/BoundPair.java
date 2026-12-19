package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.SortedSet;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog.Pair;

/**
 * A catalog pair after {@link ParityBindings#apply}: either with its values bound to the data of
 * the environment, or with the list of the values that have no binding.
 */
public sealed interface BoundPair {

  Pair pair();

  /**
   * @param esBody The ES body, bound
   * @param typed The {@code typed} node of the pair, or its {@code dashboard} node, bound
   * @param user The {@code user} node of the pair, bound
   */
  record Bound(Pair pair, JsonNode esBody, JsonNode typed, JsonNode user) implements BoundPair {}

  /**
   * @param missing The kinds and catalog values with no binding, for example {@code dacIds:3}. An
   *     email value is never listed: its kind alone is, as {@code emails}.
   */
  record NotBound(Pair pair, SortedSet<String> missing) implements BoundPair {}
}
