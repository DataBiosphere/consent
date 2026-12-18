package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.service.search.TypedSearchRequest.viewName;

import java.sql.SQLException;
import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.TypedSearchQueries.QueryBudget;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.SearchView;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.service.search.TypedSearchLimits;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchRequestParser;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse;
import org.broadinstitute.consent.http.util.ConsentLogger;

/**
 * {@code POST /api/search}: checks the request, then its targets, then hands it to the reader of
 * its view (typed search contract, sections 2 to 6 and 9).
 */
public class TypedSearchService implements ConsentLogger {

  private static final String QUERY_CANCELED = "57014";

  private final TypedSearchLimits limits;
  private final TypedSearchRequestParser parser;
  private final TypedSearchAuthorizationService authorizationService;
  private final TypedDatasetService typedDatasetService;
  private final TypedSearchQueries queries;

  public TypedSearchService(
      TypedSearchAuthorizationService authorizationService,
      TypedDatasetService typedDatasetService,
      TypedSearchQueries queries,
      TypedSearchConfiguration configuration) {
    this.authorizationService = authorizationService;
    this.typedDatasetService = typedDatasetService;
    this.queries = queries;
    this.limits = configuration.limits();
    this.parser = new TypedSearchRequestParser(limits);
  }

  public int maxBodyBytes() {
    return limits.maxBodyBytes();
  }

  /**
   * @throws TypedSearchException for a request that the contract refuses, for a target that the
   *     user cannot see (404), for a view that has no reader yet, and for queries that run past the
   *     time budget (504)
   */
  public TypedSearchResponse search(User user, byte[] body) {
    return search(SearchCaller.of(user), body);
  }

  /** The same search as {@link #search(User, byte[])}, for a caller that is already resolved. */
  public TypedSearchResponse search(SearchCaller caller, byte[] body) {
    TypedSearchRequest request = parser.parse(body, caller);
    try {
      return queries.run(
          budget ->
              dispatch(authorizationService.authorize(request, caller, budget::next), budget));
    } catch (TypedSearchException e) {
      throw e;
    } catch (RuntimeException e) {
      if (timedOut(e)) {
        throw TypedSearchException.timedOut();
      }
      // The message of a query error can hold the search text, so it is not logged.
      logWarn(
          "Typed search failed: %s, view %s, scope %s"
              .formatted(
                  e.getClass().getName(), viewName(request.view()), request.scope().scopeName()));
      throw TypedSearchException.failed();
    }
  }

  /**
   * Only the {@code datasets} view has a reader. Each other view, and a search text, which no
   * reader applies yet, fail closed with no rows returned.
   */
  TypedSearchResponse dispatch(AuthorizedSearch search, QueryBudget budget) {
    TypedSearchRequest request = search.request();
    if (request.view() != SearchView.DATASETS) {
      throw TypedSearchException.viewNotAvailable(viewName(request.view()));
    }
    if (request.search() != null && !request.search().isEmpty()) {
      throw TypedSearchException.searchNotAvailable();
    }
    return typedDatasetService.search(search, budget);
  }

  /** A query cancelled by its statement timeout, or a budget spent between two queries. */
  private static boolean timedOut(Throwable e) {
    for (Throwable cause = e; cause != null; cause = cause.getCause()) {
      if (cause instanceof QueryBudget.Exhausted
          || (cause instanceof SQLException sql && QUERY_CANCELED.equals(sql.getSQLState()))) {
        return true;
      }
    }
    return false;
  }
}
