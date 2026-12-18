package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

/**
 * The report of a replay. It holds pair ids, statuses, ids, counts and bucket values, and no
 * document content, search text, email or name.
 *
 * @param catalogVersion The git commit of the build, or {@code unknown}
 * @param summary The number of pairs with each status; the keys are the kebab-case statuses
 * @param pairs The outcome of each pair, in catalog order
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record ReplayReport(
    String catalogVersion, Map<PairStatus, Integer> summary, List<PairResult> pairs) {}
