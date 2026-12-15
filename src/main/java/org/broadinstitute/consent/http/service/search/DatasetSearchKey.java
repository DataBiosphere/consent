package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchFilterMatch.ONE_OF;
import static org.broadinstitute.consent.http.service.search.SearchFilterMatch.ONE_OF_IGNORE_CASE;
import static org.broadinstitute.consent.http.service.search.SearchFilterMatch.RANGE;
import static org.broadinstitute.consent.http.service.search.SearchValueType.BOOLEAN;
import static org.broadinstitute.consent.http.service.search.SearchValueType.NUMBER;
import static org.broadinstitute.consent.http.service.search.SearchValueType.TEXT;

import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The dataset keys of typed search: docs/plans/typed-search-datasets-registry.md, section 1. A new
 * key, or a new operation on a key, lets each caller of the view read one more field through that
 * operation, so it needs the review that a new response field gets. None of these keys reads
 * personal data.
 */
public enum DatasetSearchKey implements SearchKey {
  DATASET_NAME("datasetName", TEXT, false, null, false, true, "datasetName"),
  DATASET_IDENTIFIER("datasetIdentifier", TEXT, false, null, false, true, "datasetIdentifier"),
  STUDY_NAME("studyName", TEXT, false, null, false, true, "study.studyName"),
  ACCESS_MANAGEMENT("accessManagement", TEXT, false, ONE_OF, true, true, "accessManagement"),
  DATA_USE("dataUse", TEXT, true, ONE_OF_IGNORE_CASE, true, false, "dataUse.primary.code"),
  DATA_USE_MODIFIERS(
      "dataUseModifiers", TEXT, true, ONE_OF_IGNORE_CASE, true, false, "dataUse.secondary.code"),
  DATA_TYPE("dataType", TEXT, true, ONE_OF_IGNORE_CASE, true, false, "study.dataTypes"),
  DAC("dac", TEXT, false, ONE_OF_IGNORE_CASE, true, true, "dac.dacName"),
  PARTICIPANT_COUNT("participantCount", NUMBER, false, RANGE, false, true, "participantCount"),
  SO_APPROVAL_MODEL("soApprovalModel", TEXT, false, ONE_OF, false, false, "soApprovalModel"),
  INSTANT_APPROVAL(
      "instantApproval", BOOLEAN, false, ONE_OF, false, false, "instantApprovalEligible");

  private final String key;
  private final SearchValueType type;
  private final boolean list;
  private final SearchFilterMatch filterMatch;
  private final Set<SearchOperation> operations;
  private final List<String> paths;

  DatasetSearchKey(
      String key,
      SearchValueType type,
      boolean list,
      SearchFilterMatch filterMatch,
      boolean facet,
      boolean sort,
      String path) {
    this.key = key;
    this.type = type;
    this.list = list;
    this.filterMatch = filterMatch;
    EnumSet<SearchOperation> permitted = EnumSet.noneOf(SearchOperation.class);
    if (filterMatch != null) {
      permitted.add(SearchOperation.FILTER);
    }
    if (facet) {
      permitted.add(SearchOperation.FACET);
    }
    if (sort) {
      permitted.add(SearchOperation.SORT);
    }
    this.operations = Set.copyOf(permitted);
    this.paths = List.of(path);
  }

  @Override
  public String key() {
    return key;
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
    return Optional.ofNullable(filterMatch);
  }

  @Override
  public Set<SearchOperation> operations() {
    return operations;
  }

  @Override
  public List<String> paths() {
    return paths;
  }
}
