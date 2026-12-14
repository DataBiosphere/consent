package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchAssetType.BIOSPECIMENS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.CLINICAL_TRIALS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.FUNDING_RESOURCES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.INTELLECTUAL_PROPERTIES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.MODELS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PRESENTATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PUBLICATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.WORKSPACES;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * A sort key of one asset type: docs/plans/typed-search-assets-registry.md, section 3. Two asset
 * types can have a key of the same name, so the key belongs to its type.
 *
 * <p>The order of a page shows the values of the sort field. A key is thus permitted only on a
 * field that the row of the asset type returns. A new key on personal data needs the review that a
 * new response field gets.
 *
 * @param paths The one field of the key, as a path of the search document
 * @param personal Whether the field is personal data (assets document, section 7)
 */
public record AssetSortKey(
    SearchAssetType assetType,
    String key,
    SearchValueType type,
    List<String> paths,
    boolean personal)
    implements SearchKey {

  private static final String STUDY_NAME = "studyName";
  private static final String TITLE = "title";
  private static final String START_DATE = "startDate";
  private static final String CITATION = "citation";
  private static final String DUOS_IDENTIFIER = "duosIdentifier";
  private static final String MAINTAINER_NAME = "maintainerName";

  /** The keys whose field has a name that is not the name of the key. */
  private static final Map<String, String> ROW_FIELDS = Map.of(MAINTAINER_NAME, "maintainer.name");

  private static final Set<String> DATES =
      Set.of("dateOfCollection", START_DATE, "publishedDate", "date", "filingDate");

  private static final Set<String> BOOLEANS = Set.of(CITATION);

  /** Each of these fields is in the row of its asset type, and its table shows it today. */
  private static final Set<String> PERSONAL =
      Set.of(MAINTAINER_NAME, "donorId", "assignee", "contact");

  private static final Map<SearchAssetType, List<AssetSortKey>> KEYS =
      Map.of(
          MODELS,
          keys(
              MODELS,
              "name",
              STUDY_NAME,
              DUOS_IDENTIFIER,
              "format",
              "license",
              MAINTAINER_NAME,
              "accessManagement"),
          WORKSPACES,
          keys(
              WORKSPACES,
              "name",
              STUDY_NAME,
              DUOS_IDENTIFIER,
              "platform",
              "description",
              "accessManagement"),
          BIOSPECIMENS,
          keys(
              BIOSPECIMENS,
              STUDY_NAME,
              DUOS_IDENTIFIER,
              "sampleId",
              "specimenType",
              "donorId",
              "dateOfCollection"),
          CLINICAL_TRIALS,
          keys(
              CLINICAL_TRIALS,
              TITLE,
              STUDY_NAME,
              "identifier",
              "status",
              "phase",
              "interventionType",
              "sponsor",
              START_DATE),
          PUBLICATIONS,
          keys(
              PUBLICATIONS,
              TITLE,
              STUDY_NAME,
              "journal",
              "publishedDate",
              "pubmedId",
              "doi",
              "access",
              CITATION),
          PRESENTATIONS,
          keys(
              PRESENTATIONS,
              TITLE,
              STUDY_NAME,
              "event",
              "date",
              "location",
              "format",
              "access",
              CITATION),
          INTELLECTUAL_PROPERTIES,
          keys(
              INTELLECTUAL_PROPERTIES,
              TITLE,
              STUDY_NAME,
              "type",
              "patentNumber",
              "assignee",
              "status",
              "filingDate",
              "contact"),
          FUNDING_RESOURCES,
          keys(
              FUNDING_RESOURCES,
              STUDY_NAME,
              "fundingId",
              "funderName",
              "funderProgram",
              "grantNumber",
              "projectTitle",
              START_DATE));

  /** The sort keys of the asset type, in the order of the assets document. */
  public static List<AssetSortKey> of(SearchAssetType assetType) {
    return KEYS.get(assetType);
  }

  private static List<AssetSortKey> keys(SearchAssetType assetType, String... names) {
    return Arrays.stream(names).map(name -> key(assetType, name)).toList();
  }

  private static AssetSortKey key(SearchAssetType assetType, String name) {
    SearchValueType type = SearchValueType.TEXT;
    if (DATES.contains(name)) {
      type = SearchValueType.DATE;
    } else if (BOOLEANS.contains(name)) {
      type = SearchValueType.BOOLEAN;
    }
    String path =
        STUDY_NAME.equals(name)
            ? "study.studyName"
            : "study.assets.%s.%s"
                .formatted(assetType.sourceList(), ROW_FIELDS.getOrDefault(name, name));
    return new AssetSortKey(assetType, name, type, List.of(path), PERSONAL.contains(name));
  }

  @Override
  public boolean list() {
    return false;
  }

  @Override
  public Optional<SearchFilterMatch> filterMatch() {
    return Optional.empty();
  }

  @Override
  public Set<SearchOperation> operations() {
    return Set.of(SearchOperation.SORT);
  }
}
