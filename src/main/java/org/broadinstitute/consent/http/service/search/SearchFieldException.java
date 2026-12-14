package org.broadinstitute.consent.http.service.search;

/**
 * A search request that names a key or a projection the registry does not permit. The message goes
 * back to the caller as the body of a 400, so it names only the rule and the caller's own value.
 */
public class SearchFieldException extends RuntimeException {

  /** A key from the request is cut to this many code points (typed search contract, section 9). */
  static final int MAX_ECHOED_LENGTH = 64;

  private SearchFieldException(String message) {
    super(message);
  }

  static SearchFieldException unknownKey(SearchOperation operation, String key) {
    return new SearchFieldException("Unknown %s key: %s".formatted(operation.label(), echoed(key)));
  }

  static SearchFieldException missingKey(SearchOperation operation) {
    return new SearchFieldException("Missing %s key".formatted(operation.label()));
  }

  static SearchFieldException projectionNotPermitted(String scopeName, String projection) {
    return new SearchFieldException(
        "Projection not permitted for scope %s: %s".formatted(scopeName, echoed(projection)));
  }

  private static String echoed(String value) {
    if (value.codePointCount(0, value.length()) <= MAX_ECHOED_LENGTH) {
      return value;
    }
    return value.substring(0, value.offsetByCodePoints(0, MAX_ECHOED_LENGTH)) + "…";
  }
}
