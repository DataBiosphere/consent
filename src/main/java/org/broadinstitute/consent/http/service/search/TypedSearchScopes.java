package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.TypedSearchException.badRequest;
import static org.broadinstitute.consent.http.service.search.TypedSearchException.echoed;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.checked;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.hasNul;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.isBoolean;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.isString;
import static org.broadinstitute.consent.http.service.search.TypedSearchJson.wholeNumber;

import com.google.gson.JsonElement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;

/**
 * Reads the {@code scope} of a typed search request (typed search contract, section 3): exactly one
 * key with a valid value, which the view accepts, and which the roles of the caller can use.
 */
final class TypedSearchScopes {

  private static final String LIBRARY = "library";
  private static final String OWNED_BY_ME = "ownedByMe";
  private static final String DAC_IDS = "dacIds";
  private static final String STUDY_ID = "studyId";
  private static final String DATASET_IDS = "datasetIds";
  private static final String DATASET_IDENTIFIERS = "datasetIdentifiers";

  /** The roles that can use a scope (design section 7.4a). A scope not here is for each user. */
  private static final Map<String, Set<UserRoles>> SCOPE_ROLES =
      Map.of(
          OWNED_BY_ME,
          EnumSet.of(UserRoles.DATASUBMITTER, UserRoles.CHAIRPERSON, UserRoles.ADMIN),
          DAC_IDS,
          EnumSet.of(UserRoles.CHAIRPERSON, UserRoles.MEMBER, UserRoles.ADMIN));

  private final TypedSearchLimits limits;

  TypedSearchScopes(TypedSearchLimits limits) {
    this.limits = limits;
  }

  /**
   * @param value The {@code scope} of the request, or null when it has none
   * @throws TypedSearchException with 400 for a scope that is missing, not valid, or not accepted
   *     by the view
   */
  SearchScope parse(JsonElement value, SearchView view) {
    if (value == null) {
      throw badRequest("Missing field: scope");
    }
    if (!value.isJsonObject() || value.getAsJsonObject().size() != 1) {
      throw badRequest("The scope must have exactly one key");
    }
    Map.Entry<String, JsonElement> entry = value.getAsJsonObject().entrySet().iterator().next();
    SearchScope scope = scope(entry.getKey(), entry.getValue(), view);
    Runnable accepted =
        switch (view) {
          case DATASETS -> () -> {};
          case STUDIES -> () -> StudyProjectionPolicy.requireScope(scope);
          case ASSETS -> () -> AssetViewPolicy.requireScope(scope);
          case COUNTS -> () -> CountsViewPolicy.requireScope(scope);
        };
    checked(accepted);
    return scope;
  }

  /**
   * @throws TypedSearchException with 403 for a scope that the roles of the caller cannot use
   */
  static void requirePermitted(SearchScope scope, SearchCaller caller) {
    Set<UserRoles> roles = SCOPE_ROLES.get(scope.scopeName());
    if (roles != null && Collections.disjoint(roles, caller.roles())) {
      throw TypedSearchException.notPermitted(scope.scopeName());
    }
  }

  private SearchScope scope(String name, JsonElement target, SearchView view) {
    return switch (name) {
      case LIBRARY -> library(target);
      case OWNED_BY_ME -> {
        if (!isBoolean(target) || !target.getAsBoolean()) {
          throw invalid(name);
        }
        yield new SearchScope.OwnedByMe();
      }
      case DAC_IDS -> new SearchScope.Dacs(list(target, name, TypedSearchScopes::positiveId));
      case STUDY_ID -> {
        Integer studyId = positiveId(target);
        if (studyId == null) {
          throw invalid(name);
        }
        yield new SearchScope.Study(studyId);
      }
      case DATASET_IDS ->
          new SearchScope.Datasets(list(target, name, TypedSearchScopes::positiveId));
      case DATASET_IDENTIFIERS ->
          new SearchScope.DatasetIdentifiers(list(target, name, this::identifier));
      default ->
          throw badRequest(
              "Scope not accepted by view %s: %s"
                  .formatted(TypedSearchRequest.viewName(view), echoed(name)));
    };
  }

  private static SearchScope library(JsonElement target) {
    if (target.isJsonNull()) {
      return new SearchScope.Library(null);
    }
    if (!isString(target) || !SearchLibraries.KEYS.contains(target.getAsString())) {
      throw invalid(LIBRARY);
    }
    return new SearchScope.Library(target.getAsString());
  }

  /** A non-empty list whose elements each pass {@code element}, which gives null for a bad one. */
  private <T> List<T> list(JsonElement target, String name, Function<JsonElement, T> element) {
    if (!target.isJsonArray() || target.getAsJsonArray().isEmpty()) {
      throw invalid(name);
    }
    if (target.getAsJsonArray().size() > limits.maxScopeIds()) {
      throw badRequest("Scope %s has more than %d values".formatted(name, limits.maxScopeIds()));
    }
    List<T> values = new ArrayList<>();
    for (JsonElement value : target.getAsJsonArray()) {
      T parsed = element.apply(value);
      if (parsed == null) {
        throw invalid(name);
      }
      values.add(parsed);
    }
    return values;
  }

  private static Integer positiveId(JsonElement value) {
    Long id = wholeNumber(value);
    return id != null && id > 0 && id <= Integer.MAX_VALUE ? id.intValue() : null;
  }

  private String identifier(JsonElement value) {
    if (!isString(value)) {
      return null;
    }
    String identifier = value.getAsString();
    return identifier.isBlank()
            || identifier.codePointCount(0, identifier.length()) > limits.maxTextLength()
            || hasNul(identifier)
        ? null
        : identifier;
  }

  private static TypedSearchException invalid(String name) {
    return badRequest("Scope value not valid: " + name);
  }
}
