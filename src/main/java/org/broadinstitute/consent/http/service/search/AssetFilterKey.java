package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchAssetType.BIOSPECIMENS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.CLINICAL_TRIALS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.FUNDING_RESOURCES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.INTELLECTUAL_PROPERTIES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.MODELS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PRESENTATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PUBLICATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.WORKSPACES;
import static org.broadinstitute.consent.http.service.search.SearchFilterMatch.CONTAINS;
import static org.broadinstitute.consent.http.service.search.SearchFilterMatch.ONE_OF;
import static org.broadinstitute.consent.http.service.search.SearchFilterMatch.RANGE;
import static org.broadinstitute.consent.http.service.search.SearchValueType.DATE;
import static org.broadinstitute.consent.http.service.search.SearchValueType.NUMBER;
import static org.broadinstitute.consent.http.service.search.SearchValueType.TEXT;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The filter keys of the asset types: docs/plans/typed-search-assets-registry.md, sections 4 and 5.
 * On the tab of its type a key is a row filter, and some keys are also a facet. In each other
 * result it is a study filter: it keeps a study that has one asset of the type that matches. The
 * two bounds of a range are the exception ({@link #path(SearchRangeBound)}).
 *
 * <p>None of these keys reads personal data. A new key lets each caller read one more field of each
 * asset through a filter, so it needs the review that a new response field gets.
 */
public enum AssetFilterKey implements SearchKey {
  MODEL_FORMAT("modelFormat", MODELS, TEXT, false, CONTAINS, true, "format"),
  MODEL_LICENSE("modelLicense", MODELS, TEXT, false, CONTAINS, true, "license"),
  MODEL_CLOUD("modelCloud", MODELS, TEXT, true, CONTAINS, true, "cloud"),
  MODEL_TAGS("modelTags", MODELS, TEXT, true, CONTAINS, true, "tags"),
  MODEL_ACCESS("modelAccessManagement", MODELS, TEXT, false, ONE_OF, true, "accessManagement"),
  // The data use of a model or workspace row is the summary that consent derives and adds to the
  // document as dataUseSummary. It is not the stored data use object.
  MODEL_DATA_USE("modelDataUse", MODELS, TEXT, true, ONE_OF, true, "dataUseSummary.primary.code"),
  MODEL_DATA_USE_MODIFIERS(
      "modelDataUseModifiers", MODELS, TEXT, true, ONE_OF, true, "dataUseSummary.secondary.code"),
  WORKSPACE_TOOLS("workspaceTools", WORKSPACES, TEXT, true, CONTAINS, true, "tools"),
  WORKSPACE_PLATFORM("workspacePlatform", WORKSPACES, TEXT, false, CONTAINS, true, "platform"),
  WORKSPACE_CLOUD("workspaceCloud", WORKSPACES, TEXT, true, CONTAINS, true, "cloud"),
  WORKSPACE_ACCESS(
      "workspaceAccessManagement", WORKSPACES, TEXT, false, ONE_OF, true, "accessManagement"),
  WORKSPACE_DATA_USE(
      "workspaceDataUse", WORKSPACES, TEXT, true, ONE_OF, true, "dataUseSummary.primary.code"),
  WORKSPACE_DATA_USE_MODIFIERS(
      "workspaceDataUseModifiers",
      WORKSPACES,
      TEXT,
      true,
      ONE_OF,
      true,
      "dataUseSummary.secondary.code"),
  BIOSPECIMEN_TYPE("biospecimenType", BIOSPECIMENS, TEXT, false, ONE_OF, false, "specimenType"),
  BIOSPECIMEN_INTERVAL_UNIT(
      "biospecimenPostMortemIntervalUnit",
      BIOSPECIMENS,
      TEXT,
      false,
      ONE_OF,
      false,
      "postMortemInterval.unit"),
  BIOSPECIMEN_INTERVAL(
      "biospecimenPostMortemInterval",
      BIOSPECIMENS,
      NUMBER,
      false,
      RANGE,
      false,
      "postMortemInterval.value"),
  BIOSPECIMEN_COLLECTION_DATE(
      "biospecimenCollectionDate", BIOSPECIMENS, DATE, false, RANGE, false, "dateOfCollection"),
  BIOSPECIMEN_DATA_USE(
      "biospecimenDataUse", BIOSPECIMENS, TEXT, false, CONTAINS, true, "optionalDataUse"),
  TRIAL_STATUS("clinicalTrialStatus", CLINICAL_TRIALS, TEXT, false, ONE_OF, false, "status"),
  TRIAL_PHASE("clinicalTrialPhase", CLINICAL_TRIALS, TEXT, false, ONE_OF, false, "phase"),
  TRIAL_INTERVENTION_TYPE(
      "clinicalTrialInterventionType",
      CLINICAL_TRIALS,
      TEXT,
      false,
      CONTAINS,
      false,
      "interventionType"),
  TRIAL_REGISTRY("clinicalTrialRegistry", CLINICAL_TRIALS, TEXT, false, CONTAINS, true, "registry"),
  TRIAL_DATES(
      "clinicalTrialDates", CLINICAL_TRIALS, DATE, false, RANGE, false, "startDate", "endDate"),
  PUBLICATION_JOURNAL("publicationJournal", PUBLICATIONS, TEXT, false, ONE_OF, true, "journal"),
  PUBLICATION_ACCESS("publicationAccess", PUBLICATIONS, TEXT, false, ONE_OF, true, "access"),
  PUBLICATION_DATE(
      "publicationPublishedDate", PUBLICATIONS, DATE, false, RANGE, false, "publishedDate"),
  PRESENTATION_EVENT("presentationEvent", PRESENTATIONS, TEXT, false, ONE_OF, true, "event"),
  PRESENTATION_FORMAT("presentationFormat", PRESENTATIONS, TEXT, false, ONE_OF, true, "format"),
  PRESENTATION_ACCESS("presentationAccess", PRESENTATIONS, TEXT, false, ONE_OF, true, "access"),
  PRESENTATION_DATE("presentationDate", PRESENTATIONS, DATE, false, RANGE, false, "date"),
  IP_TYPE("ipType", INTELLECTUAL_PROPERTIES, TEXT, false, ONE_OF, true, "type"),
  IP_STATUS("ipStatus", INTELLECTUAL_PROPERTIES, TEXT, false, ONE_OF, true, "status"),
  IP_FILED_DATE("ipFiledDate", INTELLECTUAL_PROPERTIES, DATE, false, RANGE, false, "filingDate"),
  FUNDING_FUNDER_NAME(
      "fundingFunderName", FUNDING_RESOURCES, TEXT, false, ONE_OF, true, "funderName"),
  FUNDING_DATE("fundingDate", FUNDING_RESOURCES, DATE, false, RANGE, false, "startDate", "endDate");

  private final String key;
  private final SearchAssetType assetType;
  private final SearchValueType type;
  private final boolean list;
  private final SearchFilterMatch filterMatch;
  private final Set<SearchOperation> operations;
  private final List<String> paths;

  AssetFilterKey(
      String key,
      SearchAssetType assetType,
      SearchValueType type,
      boolean list,
      SearchFilterMatch filterMatch,
      boolean facet,
      String... rowFields) {
    this.key = key;
    this.assetType = assetType;
    this.type = type;
    this.list = list;
    this.filterMatch = filterMatch;
    this.operations =
        facet
            ? Set.of(SearchOperation.FILTER, SearchOperation.FACET)
            : Set.of(SearchOperation.FILTER);
    this.paths =
        Arrays.stream(rowFields)
            .map(field -> "study.assets.%s.%s".formatted(assetType.sourceList(), field))
            .toList();
  }

  @Override
  public String key() {
    return key;
  }

  /** The asset type whose rows the key reads. */
  public SearchAssetType assetType() {
    return assetType;
  }

  /**
   * Whether the key is a row filter in a result of the asset type: each row filter must match the
   * same asset. For a different type it is a study filter, and two study filters can match two
   * different assets of one study.
   */
  public boolean rowFilterOf(SearchAssetType resultType) {
    return assetType == resultType;
  }

  @Override
  public SearchValueType type() {
    return type;
  }

  @Override
  public boolean list() {
    return list;
  }

  @Override
  public Optional<SearchFilterMatch> filterMatch() {
    return Optional.of(filterMatch);
  }

  /** The facet operation is permitted only in a result of {@link #assetType}. */
  @Override
  public Set<SearchOperation> operations() {
    return operations;
  }

  /**
   * The field that one bound of a range on the key reads. A key with two fields reads the first for
   * the lower bound and the second for the upper bound. As a row filter, a trial matches if it
   * starts on or after the lower bound and ends on or before the upper bound. As a study filter,
   * the two bounds can match two different assets of the study.
   *
   * @throws IllegalArgumentException for a key that is not a range key
   */
  public String path(SearchRangeBound bound) {
    if (filterMatch != SearchFilterMatch.RANGE) {
      throw new IllegalArgumentException("Not a range key: " + key);
    }
    return switch (bound) {
      case GTE -> paths.getFirst();
      case LTE -> paths.getLast();
    };
  }

  /** The row fields of the key, as paths of the search document. */
  @Override
  public List<String> paths() {
    return paths;
  }
}
