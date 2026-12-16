package org.broadinstitute.consent.http.service.search;

import java.util.Arrays;

/**
 * The checks of an {@code assets} request that come before its keys:
 * docs/plans/typed-search-assets-registry.md, sections 1 and 2. The view has the library and
 * owned-by-me scopes, and one projection, {@code row}, for each asset type.
 *
 * <p>The order of the checks is that of the typed search contract, section 9: the scope of the view
 * (400), the authorization of the scope (403), then the asset type, the projection, and the keys
 * (400). A user who cannot use a scope thus learns nothing about the other rules.
 */
public final class AssetViewPolicy {

  /** The one projection of the view. {@link AssetRowField} has its fields. */
  public static final String ROW = "row";

  private static final String VIEW = "assets";

  private AssetViewPolicy() {}

  /**
   * The asset type that the request names, with regard to case. The endpoint must authorize the
   * scope first.
   *
   * @throws SearchFieldException for no asset type and for a value that is not an asset type
   */
  public static SearchAssetType requireAssetType(String requested) {
    if (requested == null) {
      throw SearchFieldException.missingAssetType();
    }
    return Arrays.stream(SearchAssetType.values())
        .filter(assetType -> assetType.typeName().equals(requested))
        .findFirst()
        .orElseThrow(() -> SearchFieldException.unknownAssetType(requested));
  }

  /**
   * Checks that the view accepts the scope. The endpoint must call this before it authorizes the
   * scope: a scope that the view does not accept gets a 400, also for a user who cannot use it.
   *
   * @throws SearchFieldException for the study scope, the DAC scope, and the dataset scopes
   */
  public static void requireScope(SearchScope scope) {
    libraryScopeName(VIEW, scope);
  }

  /**
   * Checks the projection of the request. The endpoint must authorize the scope first.
   *
   * @param requested The {@code projection} of the request, or null for the default
   * @throws SearchFieldException for a projection that is not {@code row}, and for a scope that
   *     {@link #requireScope} refuses
   */
  public static void requireProjection(
      SearchScope scope, SearchAssetType assetType, String requested) {
    requireScope(scope);
    if (requested != null && !ROW.equals(requested)) {
      throw SearchFieldException.unknownProjection(assetType.typeName(), requested);
    }
  }

  /**
   * The name of the scope, for a view that has the library and owned-by-me scopes only.
   *
   * @throws SearchFieldException for a scope that the view does not accept
   */
  static String libraryScopeName(String view, SearchScope scope) {
    if (scope instanceof SearchScope.Library || scope instanceof SearchScope.OwnedByMe) {
      return scope.scopeName();
    }
    throw SearchFieldException.scopeNotAccepted(view, scope.scopeName());
  }
}
