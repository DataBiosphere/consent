package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Collection;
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
   * Of the datasets, those whose study the caller created or keeps as a data custodian, and those
   * the caller created. The study can be public.
   */
  Set<Integer> datasetsOfCustodianOrCreator(SearchCaller c, Collection<Integer> datasetIds);

  /**
   * Whether the target of the scope is a study that is not public, or datasets of such studies, and
   * no grant of the caller shows it in the view.
   *
   * @param view The typed view, which decides whether the dataset creator grant applies to a study
   * @param projection The {@code projection} of the typed request, or null: on a dataset scope the
   *     submitted DAR grant applies only to the {@code datasets} view with the {@code dataUse}
   *     projection, as {@code AuthorizedSearch.rulesFor} applies it
   * @param scope The bound {@code scope} of the typed request
   */
  boolean isNonPublicWithoutGrant(SearchCaller c, String view, String projection, JsonNode scope);

  /** The published datasets of each study, so that a rule on datasets can check a study id. */
  Map<Integer, Set<Integer>> publishedDatasetsOfStudies(Collection<Integer> studyIds);
}
