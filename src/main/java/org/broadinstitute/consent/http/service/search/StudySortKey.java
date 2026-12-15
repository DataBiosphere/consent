package org.broadinstitute.consent.http.service.search;

import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * The sort keys of the {@code studies} view: docs/plans/typed-search-studies.md, section 2. The
 * view takes its facet keys from {@link DatasetSearchKey}, and its filter keys from that list and
 * from {@link AssetFilterKey}.
 *
 * <p>The order of a page shows the values of the sort field. A key on a personal data field thus
 * names the row field that the projection must return.
 */
public enum StudySortKey implements SearchKey {
  STUDY_NAME("studyName", SearchValueType.TEXT, false, List.of("study.studyName"), null),
  /** The sum of the participant counts of the datasets that match. */
  TOTAL_PARTICIPANTS(
      "totalParticipants", SearchValueType.NUMBER, false, List.of("participantCount"), null),
  /** The number of datasets that match. It reads no field of the document. */
  DATASET_COUNT("datasetCount", SearchValueType.NUMBER, false, List.of(), null),
  PHENOTYPE("phenotype", SearchValueType.TEXT, false, List.of("study.phenotype"), null),
  SPECIES("species", SearchValueType.TEXT, false, List.of("study.species"), null),
  PI_NAME("piName", SearchValueType.TEXT, false, List.of("study.piName"), "piName"),
  /** A list: the lowest value in ascending order, the highest in descending order. */
  DATA_CUSTODIAN_EMAIL(
      "dataCustodianEmail",
      SearchValueType.TEXT,
      true,
      List.of("study.dataCustodianEmail"),
      "dataCustodianEmail");

  private final String key;
  private final SearchValueType type;
  private final boolean list;
  private final List<String> paths;
  private final String personalField;

  StudySortKey(
      String key, SearchValueType type, boolean list, List<String> paths, String personalField) {
    this.key = key;
    this.type = type;
    this.list = list;
    this.paths = paths;
    this.personalField = personalField;
  }

  /** Whether the key sorts by a value that the server computes from the datasets that match. */
  public boolean aggregate() {
    return this == TOTAL_PARTICIPANTS || this == DATASET_COUNT;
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
    return Optional.empty();
  }

  @Override
  public Set<SearchOperation> operations() {
    return Set.of(SearchOperation.SORT);
  }

  @Override
  public List<String> paths() {
    return paths;
  }

  /** The field of a study row that holds the personal data this key sorts by, if it does. */
  public Optional<String> personalField() {
    return Optional.ofNullable(personalField);
  }
}
