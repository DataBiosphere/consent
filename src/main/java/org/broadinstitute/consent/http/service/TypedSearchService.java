package org.broadinstitute.consent.http.service;

import static org.broadinstitute.consent.http.service.search.TypedSearchRequest.viewName;

import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.service.search.TypedSearchLimits;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchRequestParser;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse;
import org.broadinstitute.consent.http.util.ConsentLogger;

/**
 * {@code POST /api/search}: checks a request before any data access (typed search contract,
 * sections 2 to 6 and 9), then hands it to the reader of its view.
 */
public class TypedSearchService implements ConsentLogger {

  private final TypedSearchLimits limits;
  private final TypedSearchRequestParser parser;

  public TypedSearchService(TypedSearchConfiguration configuration) {
    this.limits = configuration.limits();
    this.parser = new TypedSearchRequestParser(limits);
  }

  public int maxBodyBytes() {
    return limits.maxBodyBytes();
  }

  /**
   * @throws TypedSearchException for a request that the contract refuses, and for a view that has
   *     no reader yet
   */
  public TypedSearchResponse search(User user, byte[] body) {
    TypedSearchRequest request = parser.parse(body, SearchCaller.of(user));
    try {
      return dispatch(request);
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

  /** No view has a reader yet, so each valid request fails closed without reading data. */
  TypedSearchResponse dispatch(TypedSearchRequest request) {
    throw TypedSearchException.viewNotAvailable(viewName(request.view()));
  }
}
