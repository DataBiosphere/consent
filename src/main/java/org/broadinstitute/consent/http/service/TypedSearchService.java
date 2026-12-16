package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.service.search.TypedSearchRequest.viewName;

import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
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

  private final TypedSearchLimits limits;
  private final TypedSearchRequestParser parser;
  private final TypedSearchAuthorizationService authorizationService;

  public TypedSearchService(
      TypedSearchConfiguration configuration,
      TypedSearchAuthorizationService authorizationService) {
    this.authorizationService = authorizationService;
    this.limits = configuration.limits();
    this.parser = new TypedSearchRequestParser(limits);
  }

  public int maxBodyBytes() {
    return limits.maxBodyBytes();
  }

  /**
   * @throws TypedSearchException for a request that the contract refuses, for a target that the
   *     user cannot see (404), and for a view that has no reader yet
   */
  public TypedSearchResponse search(User user, byte[] body) {
    SearchCaller caller = SearchCaller.of(user);
    TypedSearchRequest request = parser.parse(body, caller);
    try {
      return dispatch(authorizationService.authorize(request, caller));
    } catch (TypedSearchException e) {
      throw e;
    } catch (RuntimeException e) {
      // The message of a query error can hold the search text, so it is not logged.
      logWarn(
          "Typed search failed: %s, view %s, scope %s"
              .formatted(
                  e.getClass().getName(), viewName(request.view()), request.scope().scopeName()));
      throw TypedSearchException.failed();
    }
  }

  /** No view has a reader yet, so each authorized request fails closed, with no rows returned. */
  TypedSearchResponse dispatch(AuthorizedSearch search) {
    throw TypedSearchException.viewNotAvailable(viewName(search.request().view()));
  }
}
