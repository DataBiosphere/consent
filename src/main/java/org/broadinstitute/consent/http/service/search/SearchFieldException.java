package org.broadinstitute.consent.http.service.search;

/**
 * A search request that names a key, a projection, a scope, or an asset type that the registry does
 * not permit. The message goes back to the caller as the body of a 400, so it names only the rule
 * and the caller's own value.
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

  static SearchFieldException projectionNotPermittedForRole(String projection) {
    return new SearchFieldException(
        "Projection not permitted for the role: %s".formatted(echoed(projection)));
  }

  static SearchFieldException unknownProjection(String assetType, String projection) {
    return new SearchFieldException(
        "Unknown projection for %s: %s".formatted(assetType, echoed(projection)));
  }

  static SearchFieldException scopeNotAccepted(String view, String scopeName) {
    return new SearchFieldException("Scope not accepted by view %s: %s".formatted(view, scopeName));
  }

  static SearchFieldException sortNotPermitted(String projection, String key) {
    return new SearchFieldException(
        "Sort key not permitted for projection %s: %s".formatted(projection, echoed(key)));
  }

  static SearchFieldException missingAssetType() {
    return new SearchFieldException("Missing field: assetType");
  }

  static SearchFieldException unknownAssetType(String assetType) {
    return new SearchFieldException("Unknown asset type: %s".formatted(echoed(assetType)));
  }

  private static String echoed(String value) {
    if (value.codePointCount(0, value.length()) <= MAX_ECHOED_LENGTH) {
      return value;
    }
    return value.substring(0, value.offsetByCodePoints(0, MAX_ECHOED_LENGTH)) + "…";
  }
}
