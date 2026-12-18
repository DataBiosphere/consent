package org.broadinstitute.consent.http.service.search;

/**
 * A typed search request that the endpoint refuses, with the status and the message of the response
 * (typed search contract, section 9). A message names the field or the limit, and never the search
 * text or a filter value.
 */
public class TypedSearchException extends RuntimeException {

  static final int MAX_ECHOED_LENGTH = 64;

  private final int status;

  private TypedSearchException(int status, String message) {
    super(message);
    this.status = status;
  }

  public int status() {
    return status;
  }

  static TypedSearchException badRequest(String message) {
    return new TypedSearchException(400, message);
  }

  static TypedSearchException notPermitted(String scopeName) {
    return new TypedSearchException(403, "Not permitted: " + scopeName);
  }

  /** A target that the caller cannot see, or that does not exist: both give the same message. */
  public static TypedSearchException notFound(String scopeName) {
    return new TypedSearchException(404, "Not found: " + scopeName);
  }

  /** A view whose reader is not built yet: the request gets no rows. */
  public static TypedSearchException viewNotAvailable(String view) {
    return new TypedSearchException(501, "View not available: " + view);
  }

  /** A search text, which no reader applies yet: the request gets no rows. */
  public static TypedSearchException searchNotAvailable() {
    return new TypedSearchException(501, "Search text not available");
  }

  /** The queries of the request ran past its time budget. */
  public static TypedSearchException timedOut() {
    return new TypedSearchException(504, "Search timed out");
  }

  /** A failure of the server. The message is fixed, so no exception text reaches the caller. */
  public static TypedSearchException failed() {
    return new TypedSearchException(500, "Search failed");
  }

  /** A value from the request, cut so that a message cannot carry a long input back. */
  static String echoed(String value) {
    if (value.codePointCount(0, value.length()) <= MAX_ECHOED_LENGTH) {
      return value;
    }
    return value.substring(0, value.offsetByCodePoints(0, MAX_ECHOED_LENGTH)) + "…";
  }
}
