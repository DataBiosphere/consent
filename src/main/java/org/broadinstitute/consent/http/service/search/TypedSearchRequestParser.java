package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.TypedSearchException.badRequest;
import static org.broadinstitute.consent.http.service.search.TypedSearchException.echoed;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.checked;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.hasNul;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.string;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.wrapped;
import static org.broadinstitute.consent.http.service.search.TypedSearchRequest.viewName;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.broadinstitute.consent.http.models.SearchCaller;

/**
 * Reads a typed search body and checks it before any data access, in the order of the typed search
 * contract, section 9: the view and the scope (400), the roles that can use the scope (403), then
 * the rest of the request (400). {@code TypedSearchAuthorizationService} checks the target ids of
 * the scope.
 */
public final class TypedSearchRequestParser {

  static final String VIEW = "view";
  static final String ASSET_TYPE = "assetType";
  static final String SCOPE = "scope";
  static final String SEARCH = "search";
  static final String FILTERS = "filters";
  static final String FACETS = "facets";
  static final String SORT = "sort";
  static final String PAGE = "page";
  static final String PROJECTION = "projection";

  private static final Set<String> COMMON_FIELDS = Set.of(VIEW, SCOPE, SEARCH, FILTERS);
  private static final Set<String> ROW_FIELDS =
      Set.of(VIEW, SCOPE, SEARCH, FILTERS, FACETS, SORT, PAGE, PROJECTION);
  private static final Set<String> ALL_FIELDS =
      Set.of(VIEW, ASSET_TYPE, SCOPE, SEARCH, FILTERS, FACETS, SORT, PAGE, PROJECTION);

  private static final Map<SearchView, Set<String>> VIEW_FIELDS =
      Map.of(
          SearchView.DATASETS, ROW_FIELDS,
          SearchView.STUDIES, ROW_FIELDS,
          SearchView.ASSETS, ALL_FIELDS,
          SearchView.COUNTS, COMMON_FIELDS);

  private final TypedSearchLimits limits;

  public TypedSearchRequestParser(TypedSearchLimits limits) {
    this.limits = limits;
  }

  /**
   * @throws TypedSearchException with 400 for a request that breaks the contract, and with 403 for
   *     a scope that the roles of the caller cannot use
   */
  public TypedSearchRequest parse(byte[] body, SearchCaller caller) {
    JsonObject request = TypedSearchJsonBody.read(body);
    SearchView view = view(request);
    SearchScope scope = new TypedSearchScopes(limits).parse(request.get(SCOPE), view);
    TypedSearchScopes.requirePermitted(scope, caller);
    requireFields(request, view);
    SearchAssetType assetType = view == SearchView.ASSETS ? assetType(request) : null;
    String search = text(request, SEARCH);
    String projection = projection(request, view, assetType, scope, caller);
    List<SearchFilter> filters =
        new TypedSearchFilters(limits)
            .parse(request.get(FILTERS), keys(view, assetType, SearchOperation.FILTER));
    TypedSearchResultOptions options = new TypedSearchResultOptions(limits);
    String target = assetType == null ? viewName(view) : assetType.typeName();
    List<TypedSearchRequest.Facet> facets =
        options.facets(request.get(FACETS), keys(view, assetType, SearchOperation.FACET), target);
    TypedSearchRequest.Sort sort =
        TypedSearchResultOptions.sort(
            request.get(SORT), keys(view, assetType, SearchOperation.SORT), target);
    if (sort != null && view == SearchView.STUDIES) {
      requireStudySort(sort, projection);
    }
    TypedSearchRequest.Page page =
        view == SearchView.COUNTS ? null : options.page(request.get(PAGE));
    return new TypedSearchRequest(
        view, assetType, scope, search, filters, facets, sort, page, projection);
  }

  private static SearchView view(JsonObject request) {
    JsonElement value = request.get(VIEW);
    if (value == null) {
      throw badRequest("Missing field: view");
    }
    String name = string(value, VIEW);
    return Arrays.stream(SearchView.values())
        .filter(view -> viewName(view).equals(name))
        .findFirst()
        .orElseThrow(() -> badRequest("Unknown view: " + echoed(name)));
  }

  private static void requireFields(JsonObject request, SearchView view) {
    for (String name : request.keySet()) {
      if (!ALL_FIELDS.contains(name)) {
        throw badRequest("Unknown field: " + echoed(name));
      }
      if (!VIEW_FIELDS.get(view).contains(name)) {
        throw badRequest("Field not accepted by view %s: %s".formatted(viewName(view), name));
      }
    }
  }

  private static SearchAssetType assetType(JsonObject request) {
    JsonElement value = request.get(ASSET_TYPE);
    String name = value == null ? null : string(value, ASSET_TYPE);
    return wrapped(() -> AssetViewPolicy.requireAssetType(name));
  }

  /** The search text, or null when it is absent or empty. */
  private String text(JsonObject request, String name) {
    JsonElement value = request.get(name);
    if (value == null) {
      return null;
    }
    String text = string(value, name);
    if (text.codePointCount(0, text.length()) > limits.maxTextLength()) {
      throw badRequest(
          "Field %s is longer than %d characters".formatted(name, limits.maxTextLength()));
    }
    if (hasNul(text)) {
      throw badRequest("Field %s has a NUL character".formatted(name));
    }
    return text.isEmpty() ? null : text;
  }

  private static String projection(
      JsonObject request,
      SearchView view,
      SearchAssetType assetType,
      SearchScope scope,
      SearchCaller caller) {
    JsonElement value = request.get(PROJECTION);
    String requested = value == null ? null : string(value, PROJECTION);
    return switch (view) {
      case DATASETS ->
          wrapped(() -> DatasetProjectionPolicy.resolve(caller, scope, requested)).projectionName();
      case STUDIES ->
          wrapped(() -> StudyProjectionPolicy.resolve(scope, requested)).projectionName();
      case ASSETS -> {
        checked(() -> AssetViewPolicy.requireProjection(scope, assetType, requested));
        yield AssetViewPolicy.ROW;
      }
      case COUNTS -> null;
    };
  }

  private static Function<String, SearchKey> keys(
      SearchView view, SearchAssetType assetType, SearchOperation operation) {
    return assetType == null
        ? key -> SearchFieldRegistry.require(view, operation, key)
        : key -> SearchFieldRegistry.requireAssetKey(assetType, operation, key);
  }

  /** A sort by a personal field needs a projection that returns the field. */
  private static void requireStudySort(TypedSearchRequest.Sort sort, String projection) {
    StudyProjection studyProjection =
        Arrays.stream(StudyProjection.values())
            .filter(candidate -> candidate.projectionName().equals(projection))
            .findFirst()
            .orElseThrow();
    wrapped(() -> StudyProjectionPolicy.requireSort(sort.key().key(), studyProjection));
  }
}
