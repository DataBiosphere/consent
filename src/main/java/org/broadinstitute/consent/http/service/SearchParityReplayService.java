package org.broadinstitute.consent.http.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.ws.rs.BadRequestException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.service.search.parity.BoundPair;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.Bound;
import org.broadinstitute.consent.http.service.search.parity.BoundPair.NotBound;
import org.broadinstitute.consent.http.service.search.parity.EsSide;
import org.broadinstitute.consent.http.service.search.parity.PairResult;
import org.broadinstitute.consent.http.service.search.parity.PairStatus;
import org.broadinstitute.consent.http.service.search.parity.ParityBindings;
import org.broadinstitute.consent.http.service.search.parity.ParityComparison;
import org.broadinstitute.consent.http.service.search.parity.ReplayReport;
import org.broadinstitute.consent.http.service.search.parity.ReplayRequest;
import org.broadinstitute.consent.http.service.search.parity.RuleContext;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog.Pair;
import org.broadinstitute.consent.http.service.search.parity.SideResult;
import org.broadinstitute.consent.http.service.search.parity.SyntheticCaller;
import org.broadinstitute.consent.http.service.search.parity.TypedSide;
import org.broadinstitute.consent.http.util.ConsentLogger;

/**
 * Replays each pair of the search pair catalog against Elasticsearch and the typed search, one pair
 * at a time, and compares the two sides. It reads only, and it logs no body, search text or user
 * value.
 */
public class SearchParityReplayService implements ConsentLogger {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String UNKNOWN_VERSION = "unknown";

  private final ElasticSearchService es;
  private final TypedSearchService typed;
  private final DashboardSearchService esDashboards;
  private final DashboardSearchService pgDashboards;
  private final RuleContext rules;
  private final Supplier<List<Pair>> catalog;

  public SearchParityReplayService(
      ElasticSearchService es,
      TypedSearchService typed,
      DashboardSearchService esDashboards,
      DashboardSearchService pgDashboards,
      RuleContext rules) {
    this(es, typed, esDashboards, pgDashboards, rules, SearchParityReplayService::readCatalog);
  }

  SearchParityReplayService(
      ElasticSearchService es,
      TypedSearchService typed,
      DashboardSearchService esDashboards,
      DashboardSearchService pgDashboards,
      RuleContext rules,
      Supplier<List<Pair>> catalog) {
    this.es = es;
    this.typed = typed;
    this.esDashboards = esDashboards;
    this.pgDashboards = pgDashboards;
    this.rules = rules;
    this.catalog = catalog;
  }

  /**
   * @param allowUserBindings Whether {@code userIds} and {@code emails} bindings are accepted,
   *     which only the corpus test may do
   * @throws BadRequestException for user bindings that are not allowed, and for a filter that
   *     matches no pair
   */
  public ReplayReport replay(ReplayRequest request, boolean allowUserBindings) {
    if (!allowUserBindings && request.bindings().hasUserBindings()) {
      throw new BadRequestException("userIds and emails bindings are not accepted");
    }
    List<Pair> pairs = select(catalog.get(), request.pairs());
    long start = System.nanoTime();
    logInfo("Search parity replay started: %d pairs".formatted(pairs.size()));
    List<PairResult> results = new ArrayList<>();
    Map<PairStatus, Integer> summary = new EnumMap<>(PairStatus.class);
    for (PairStatus status : PairStatus.values()) {
      summary.put(status, 0);
    }
    for (Pair pair : pairs) {
      PairResult result = replayPair(pair, request.bindings());
      results.add(result);
      summary.merge(result.status(), 1, Integer::sum);
    }
    logInfo(
        "Search parity replay finished: %d ms, %s"
            .formatted((System.nanoTime() - start) / 1_000_000, summary));
    return new ReplayReport(catalogVersion(), summary, results);
  }

  private static List<Pair> select(List<Pair> all, List<String> filters) {
    if (filters.isEmpty()) {
      return all;
    }
    List<Pair> selected =
        all.stream().filter(p -> filters.stream().anyMatch(f -> matches(f, p.id()))).toList();
    if (selected.isEmpty()) {
      throw new BadRequestException("No pair matches the filter");
    }
    return selected;
  }

  private static boolean matches(String filter, String id) {
    return filter.endsWith("*")
        ? id.startsWith(filter.substring(0, filter.length() - 1))
        : filter.equals(id);
  }

  private PairResult replayPair(Pair pair, ParityBindings bindings) {
    String id = pair.id();
    if (pair.node().has("browser")) {
      return outcome(id, PairStatus.NOT_AVAILABLE, "browser step");
    }
    BoundPair bound = ParityBindings.apply(pair, bindings);
    if (bound instanceof NotBound notBound) {
      return outcome(id, PairStatus.NOT_BOUND, "missing " + String.join(", ", notBound.missing()));
    }
    Bound b = (Bound) bound;
    boolean dashboard = pair.node().has("dashboard");
    JsonNode userNode = b.user() == null ? MAPPER.createObjectNode() : b.user();
    SearchCaller caller = SyntheticCaller.of(userNode);
    SideResult typedSide;
    try {
      typedSide =
          dashboard
              ? TypedSide.readDashboard(
                  callDashboard(pgDashboards, b.typed(), SyntheticCaller.user(userNode)))
              : TypedSide.read(typed.search(caller, MAPPER.writeValueAsBytes(b.typed())));
    } catch (TypedSearchException e) {
      if (e.status() == 501) {
        return outcome(id, PairStatus.NOT_AVAILABLE, e.getMessage());
      }
      if (e.status() != 404) {
        return error(id, e);
      }
      typedSide = SideResult.ofRefused();
    } catch (Exception e) {
      return error(id, e);
    }
    try {
      SideResult esSide;
      if (dashboard) {
        esSide =
            EsSide.readDashboard(
                callDashboard(esDashboards, b.typed(), SyntheticCaller.user(userNode)));
      } else {
        ObjectNode body = EsSide.withTieBreak(b.esBody(), b.typed());
        String raw = requireComplete(es.searchDatasetsRaw(MAPPER.writeValueAsString(body)));
        esSide = EsSide.read(raw, b.typed(), body);
      }
      return ParityComparison.compare(b, caller, esSide, typedSide, rules);
    } catch (Exception e) {
      return error(id, e);
    }
  }

  private static Object callDashboard(DashboardSearchService service, JsonNode node, User user) {
    String method = node.path("method").asText();
    return switch (method) {
      case "getDataLibraryCounts" -> service.getDataLibraryCounts(user);
      case "getDataSubmissionCount" -> service.getDataSubmissionCount(user);
      case "getInstitutionLibraryCounts" -> service.getInstitutionLibraryCounts(user);
      case "getDacSearchCounts" -> {
        List<Integer> dacIds = new ArrayList<>();
        node.path("dacIds").forEach(n -> dacIds.add(n.asInt()));
        yield service.getDacSearchCounts(user, node.path("isChair").asBoolean(false), dacIds);
      }
      default -> throw new IllegalArgumentException("Unknown dashboard method");
    };
  }

  private static PairResult outcome(String id, PairStatus status, String reason) {
    return new PairResult(id, status, reason, List.of(), List.of(), null);
  }

  /** The exception class only: a message can hold search text. */
  /**
   * An ES search can return HTTP 200 with only part of its result: it timed out, or a shard failed.
   * Such a side is not compared; the pair is an {@code error}.
   */
  static String requireComplete(String raw) throws IOException {
    JsonNode response = MAPPER.readTree(raw);
    if (response.path("timed_out").asBoolean(false)
        || response.path("_shards").path("failed").asInt(0) > 0) {
      throw new PartialEsResponseException();
    }
    return raw;
  }

  /** ES returned only part of its result. The class name is the reason of the {@code error}. */
  static final class PartialEsResponseException extends RuntimeException {
    PartialEsResponseException() {
      super("Elasticsearch returned a partial result");
    }
  }

  private static PairResult error(String id, Exception e) {
    return outcome(id, PairStatus.ERROR, e.getClass().getSimpleName());
  }

  private static List<Pair> readCatalog() {
    try {
      return SearchPairCatalog.pairs();
    } catch (IOException e) {
      throw new IllegalStateException("The search pair catalog cannot be read", e);
    }
  }

  /** The git commit of the build, or {@code unknown}. */
  private static String catalogVersion() {
    try (InputStream in = SearchParityReplayService.class.getResourceAsStream("/git.properties")) {
      if (in == null) {
        return UNKNOWN_VERSION;
      }
      JsonNode props = MAPPER.readTree(new String(in.readAllBytes(), StandardCharsets.UTF_8));
      return props.hasNonNull("git.commit.id")
          ? props.get("git.commit.id").asText()
          : UNKNOWN_VERSION;
    } catch (IOException | RuntimeException e) {
      return UNKNOWN_VERSION;
    }
  }
}
