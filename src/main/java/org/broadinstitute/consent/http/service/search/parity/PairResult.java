package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * The outcome of one pair.
 *
 * @param id The pair id
 * @param status The status
 * @param reason Why the pair has no comparison, for example {@code browser step}; never document
 *     content
 * @param differences The differences found, in the order of the compared fields
 * @param rules The kebab-case names of the pair's rules whose check explained at least one
 *     difference, in the order of the pair's {@code changes}
 * @param changeStatus For an expected change, or a refusal that a rule explains: {@code proposed}
 *     when one {@code changes} entry of an explaining rule is proposed, else {@code decided}. Null
 *     for every other status.
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record PairResult(
    String id,
    PairStatus status,
    String reason,
    List<Difference> differences,
    List<String> rules,
    String changeStatus) {

  public PairResult {
    differences = List.copyOf(differences);
    rules = List.copyOf(rules);
  }
}
