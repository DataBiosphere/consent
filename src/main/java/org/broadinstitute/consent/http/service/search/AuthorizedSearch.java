package org.broadinstitute.consent.http.service.search;

import java.util.Set;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules;

/**
 * A typed search request whose targets the caller may search, with the caller. By convention, only
 * {@code TypedSearchAuthorizationService} makes this object in production code, so a reader of a
 * view can rely on the check having run. The public constructor of a record cannot enforce that: do
 * not call it elsewhere.
 *
 * @param request The request that passed the parser
 * @param caller Who is searching
 * @param datasetIds The distinct targets of the {@code datasetIds} and {@code datasetIdentifiers}
 *     scopes; empty for each other scope
 */
public record AuthorizedSearch(
    TypedSearchRequest request, SearchCaller caller, Set<Integer> datasetIds) {

  public AuthorizedSearch {
    datasetIds = Set.copyOf(datasetIds);
  }

  /**
   * The visibility rules for the rows of one view. A {@code counts} request calls this once for
   * each row view it counts. A reader that lists dataset ids calls {@code
   * VisibleDatasetService.findVisibleDatasetIds(AuthorizedSearch, SearchView)} instead, which picks
   * the finder that fits the view.
   *
   * @throws IllegalArgumentException for the {@code counts} view, which has no rows
   * @throws TypedSearchException for a branded library whose rules are not built yet
   */
  public VisibleDatasetRules rulesFor(SearchView rowView) {
    if (rowView == SearchView.COUNTS) {
      throw new IllegalArgumentException("The counts view has no rows to apply rules to");
    }
    boolean datasets = rowView == SearchView.DATASETS;
    boolean dataUse = DatasetProjection.DATA_USE.projectionName().equals(request.projection());
    return switch (request.scope()) {
      case SearchScope.Library library -> {
        // The approved rule applies only to the dataset rows of a library.
        VisibleDatasetRules.Scope scope = libraryScope(library);
        yield new VisibleDatasetRules(true, false, false, datasets, scope);
      }
      case SearchScope.OwnedByMe ignored ->
          new VisibleDatasetRules(
              false, false, false, false, new VisibleDatasetRules.OwnedByCaller());
      case SearchScope.Dacs dacs ->
          new VisibleDatasetRules(
              false, false, false, false, new VisibleDatasetRules.Dacs(Set.copyOf(dacs.dacIds())));
      case SearchScope.Study study ->
          new VisibleDatasetRules(
              true, true, false, false, new VisibleDatasetRules.Study(study.studyId()));
      case SearchScope.Datasets _, SearchScope.DatasetIdentifiers _ ->
          new VisibleDatasetRules(
              true, true, datasets && dataUse, false, new VisibleDatasetRules.Datasets(datasetIds));
    };
  }

  private VisibleDatasetRules.Scope libraryScope(SearchScope.Library library) {
    String key = library.libraryKey();
    if (key == null) {
      return new VisibleDatasetRules.FullLibrary();
    }
    if (SearchLibraries.MY_INSTITUTION.equals(key)) {
      return new VisibleDatasetRules.Library(Set.of(), Set.of(), caller.institutionId());
    }
    throw TypedSearchException.libraryNotAvailable(key);
  }
}
