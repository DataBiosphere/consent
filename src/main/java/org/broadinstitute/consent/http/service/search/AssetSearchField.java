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
import java.util.Set;

/**
 * A field of the entries of one asset list that the {@code search} text matches:
 * docs/plans/typed-search-assets-registry.md, section 6. The search of each view matches the fields
 * of each asset type, and a match keeps the study.
 *
 * <p>A search reads only these fields, never an entry as a whole: an entry also holds personal data
 * that no row returns. A text match shows that a value belongs to a study. Today the search matches
 * the personal fields below, and this list keeps that. Product has not confirmed it (DT-4503, point
 * O4). To end the match, remove the field here.
 *
 * <p>A change to the search fields can need a rebuild of the stored search text: see {@code
 * DatasetPublication}.
 *
 * @param field The name of the field in the entry. A dot names a field of an object.
 */
public record AssetSearchField(SearchAssetType assetType, String field, boolean personal)
    implements SearchTextField {

  private static final String TAGS = "tags";
  private static final String URL = "url";
  private static final String TITLE = "title";
  private static final String DUOS_IDENTIFIER = "duosIdentifier";

  /** The personal data of each asset type that the search matches (assets document, section 7). */
  private static final Map<SearchAssetType, Set<String>> PERSONAL =
      Map.of(
          MODELS, Set.of("maintainer.name", "maintainer.email"),
          BIOSPECIMENS, Set.of("donorId"),
          PUBLICATIONS, Set.of("authors.name"),
          // No row returns the authors of a presentation, but the search matches them today.
          PRESENTATIONS, Set.of("authors", "presenter.name"),
          INTELLECTUAL_PROPERTIES, Set.of("assignee", "contact"));

  private static final Map<SearchAssetType, List<AssetSearchField>> FIELDS =
      Map.of(
          MODELS,
          fields(
              MODELS,
              "name",
              "format",
              "license",
              "cloud",
              TAGS,
              "description",
              URL,
              "trainedOnDatasets",
              "maintainer.name",
              "maintainer.email",
              DUOS_IDENTIFIER),
          WORKSPACES,
          fields(
              WORKSPACES,
              "name",
              "platform",
              "description",
              "tools",
              "cloud",
              TAGS,
              URL,
              DUOS_IDENTIFIER),
          BIOSPECIMENS,
          fields(BIOSPECIMENS, "sampleId", "specimenType", "donorId", DUOS_IDENTIFIER),
          CLINICAL_TRIALS,
          fields(
              CLINICAL_TRIALS,
              TITLE,
              "sponsor",
              "identifier",
              "registry",
              TAGS,
              "interventionType",
              "phase",
              "status"),
          PUBLICATIONS,
          fields(PUBLICATIONS, TITLE, "journal", "doi", "pubmedId", "authors.name", TAGS),
          PRESENTATIONS,
          fields(
              PRESENTATIONS,
              TITLE,
              "event",
              "location",
              "authors",
              "presenter.name",
              "format",
              TAGS),
          INTELLECTUAL_PROPERTIES,
          fields(
              INTELLECTUAL_PROPERTIES,
              TITLE,
              "type",
              "assignee",
              "patentNumber",
              "status",
              "contact",
              TAGS),
          FUNDING_RESOURCES,
          fields(
              FUNDING_RESOURCES,
              "fundingId",
              "funderName",
              "funderProgram",
              "grantNumber",
              "projectTitle",
              URL,
              TAGS));

  /** The search fields of the asset type, in the order of the assets document. */
  public static List<AssetSearchField> of(SearchAssetType assetType) {
    return FIELDS.get(assetType);
  }

  /** The search fields of each asset type. */
  public static List<AssetSearchField> all() {
    return Arrays.stream(SearchAssetType.values()).flatMap(type -> of(type).stream()).toList();
  }

  private static List<AssetSearchField> fields(SearchAssetType assetType, String... names) {
    Set<String> personal = PERSONAL.getOrDefault(assetType, Set.of());
    return Arrays.stream(names)
        .map(name -> new AssetSearchField(assetType, name, personal.contains(name)))
        .toList();
  }

  @Override
  public String path() {
    return "study.assets.%s.%s".formatted(assetType.sourceList(), field);
  }
}
