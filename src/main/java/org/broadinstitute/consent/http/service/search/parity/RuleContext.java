package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.broadinstitute.consent.http.models.SearchCaller;

/** The data that the rule checks of {@link ParityComparison} read. */
public interface RuleContext {

  /**
   * Of the datasets, those of a study that is not public where the caller is the study's creator or
   * custodian, created the dataset, or has a submitted DAR on it. A role that sees every study is
   * not a grant.
   */
  Set<Integer> nonPublicStudiesWithGrant(SearchCaller c, Collection<Integer> datasetIds);

  /**
   * Of the datasets, those of a study that is not public that the caller sees only by a grant that
   * the typed search applies to the rows of this request. The view and the scope decide the grants:
   * the library scope applies no submitted DAR grant, and the studies and assets views apply no
   * dataset creator grant. A request that the typed search does not accept gives no dataset.
   *
   * <p>The default keeps the grants of {@link #nonPublicStudiesWithGrant(SearchCaller,
   * Collection)}, for a context that does not read the request.
   *
   * @param typed The bound typed request of the pair
   */
  default Set<Integer> nonPublicStudiesWithGrant(
      SearchCaller c, JsonNode typed, Collection<Integer> datasetIds) {
    return nonPublicStudiesWithGrant(c, datasetIds);
  }

  /**
   * Of the datasets, those whose study the caller created or keeps as a data custodian, and those
   * the caller created. The study can be public.
   */
  Set<Integer> datasetsOfCustodianOrCreator(SearchCaller c, Collection<Integer> datasetIds);

  /**
   * Whether the target of the scope is a study that is not public, or datasets of such studies, and
   * no grant of the caller shows it in the view.
   *
   * @param view The typed view, which decides whether the dataset creator grant applies to a study
   * @param projection The {@code projection} of the typed request, or null for the default of the
   *     scope: on a dataset scope the submitted DAR grant applies only to the {@code datasets} view
   *     with the {@code dataUse} projection, as {@code AuthorizedSearch.rulesFor} applies it
   * @param scope The bound {@code scope} of the typed request
   */
  boolean isNonPublicWithoutGrant(SearchCaller c, String view, String projection, JsonNode scope);

  /**
   * Of the datasets, those with a value of the dataset key that holds one of the values only as
   * words inside a longer value, and no value equal to it, without regard to case.
   */
  Set<Integer> datasetsMatchingOnlyAsWords(
      String key, List<String> values, Collection<Integer> datasetIds);

  /**
   * Of the datasets, those whose study has an asset value for the filter key that holds a filter
   * value as part of a longer value, and no value equal to it, without regard to case. Only a key
   * whose filter matches part of a value takes part.
   *
   * @param filter A typed filter: {@code key} and {@code values}
   */
  Set<Integer> datasetsMatchingAssetValuePartly(JsonNode filter, Collection<Integer> datasetIds);

  /**
   * The part of the caller's My Data Submissions total that the datasets the caller keeps only as a
   * data custodian give: those whose study the caller keeps as a custodian, when the caller created
   * neither the dataset nor its study. It is the total of the caller's owned datasets less the
   * total without these, counted as PostgresDashboardSearchService.getDataSubmissionCount counts
   * (DashboardSearchCounts.submissionTotal: studies, datasets and the assets of the studies). ES
   * finds the caller's rows by creator and study submitter ids, so these are the owned rows that
   * only its custodian email clause can find.
   */
  long submissionTotalOnlyAsCustodian(SearchCaller c);

  /** The published datasets of each study, so that a rule on datasets can check a study id. */
  Map<Integer, Set<Integer>> publishedDatasetsOfStudies(Collection<Integer> studyIds);
}
