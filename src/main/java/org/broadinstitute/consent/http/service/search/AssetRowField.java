package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchAssetType.BIOSPECIMENS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.CLINICAL_TRIALS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.FUNDING_RESOURCES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.INTELLECTUAL_PROPERTIES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.MODELS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PRESENTATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PUBLICATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.WORKSPACES;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * A field of the {@code row} projection of one asset type, which is the only projection of the
 * {@code assets} view: docs/plans/typed-search-assets-registry.md, section 2. Each row also has
 * {@code studyId}, {@code studyName}, and {@code assetKey}, which do not come from the entry.
 *
 * <p>An entry of an asset list is a free-form map in the search document. A row returns only the
 * fields that are here, and each as a value of its kind. A field that is not here is denied: the
 * donor fields of a biospecimen other than the donor id, the ORCID of an author, the email of a
 * presenter, and the authors of a presentation are personal data that no page shows.
 *
 * @param name The name of the field in the row. A dot names a field of an object.
 * @param source The name of the field in the entry of the search document
 * @param personal Whether the field is personal data (assets document, section 7)
 */
public record AssetRowField(String name, String source, Kind kind, boolean personal) {

  /** The type of the value that a row returns for a field. */
  public enum Kind {
    INTEGER,
    /** A number that can have a fraction. */
    NUMBER,
    TEXT,
    BOOLEAN,
    /** One text or a list of texts, as stored. */
    TEXTS,
    /** One of the three access management values. A different value is absent. */
    ACCESS_MANAGEMENT,
    /** The data use summary that consent derives. It is always present. */
    DATA_USE,
    /** A list of objects, of which the row returns the {@code name} only. */
    NAMES
  }

  private static final String URL = "url";
  private static final String TITLE = "title";
  // The name of a row field, not a cryptographic key (semgrep HARD_CODE_KEY).
  // nosemgrep
  private static final String DESCRIPTION = "description";
  private static final String DUOS_IDENTIFIER = "duosIdentifier";
  private static final AssetRowField TAGS = of("tags", Kind.TEXTS);
  private static final AssetRowField CLOUD = of("cloud", Kind.TEXTS);
  private static final AssetRowField CITATION = of("citation", Kind.BOOLEAN);
  private static final AssetRowField ACCESS_MANAGEMENT =
      of("accessManagement", Kind.ACCESS_MANAGEMENT);
  private static final AssetRowField DATA_USE =
      new AssetRowField("dataUse", "dataUseSummary", Kind.DATA_USE, false);

  private static final Map<SearchAssetType, List<AssetRowField>> FIELDS =
      Map.of(
          MODELS,
          fields(
              of("modelId", Kind.INTEGER),
              texts(DUOS_IDENTIFIER, "name", DESCRIPTION, URL, "format", "license"),
              CLOUD,
              of("trainedOnDatasets", Kind.TEXTS),
              personal("maintainer.name"),
              personal("maintainer.email"),
              TAGS,
              ACCESS_MANAGEMENT,
              DATA_USE),
          WORKSPACES,
          fields(
              of("workspaceId", Kind.INTEGER),
              texts(DUOS_IDENTIFIER, "name", "platform", URL, DESCRIPTION),
              of("tools", Kind.TEXTS),
              CLOUD,
              TAGS,
              ACCESS_MANAGEMENT,
              DATA_USE),
          BIOSPECIMENS,
          fields(
              of("biospecimenId", Kind.INTEGER),
              texts("sampleId", DUOS_IDENTIFIER),
              personal("donorId"),
              texts(
                  "specimenType", "preservationMethod", "preservationDetails", "dateOfCollection"),
              of("postMortemInterval.value", Kind.NUMBER),
              texts(
                  "postMortemInterval.unit",
                  "pathology",
                  "organization",
                  "sourceSite",
                  "optionalDataUse")),
          CLINICAL_TRIALS,
          fields(
              texts(
                  "clinicalTrialId",
                  TITLE,
                  "registry",
                  "identifier",
                  "status",
                  "sponsor",
                  "startDate",
                  "endDate",
                  "interventionType",
                  DESCRIPTION,
                  "phase",
                  URL),
              TAGS),
          PUBLICATIONS,
          fields(
              texts("publicationId", TITLE, "pubmedId", "publishedDate"),
              new AssetRowField("authors", "authors", Kind.NAMES, true),
              texts("bibliographicCitation", "datasetCitation"),
              CITATION,
              texts("journal", "doi", URL, "access"),
              TAGS),
          PRESENTATIONS,
          fields(
              texts("presentationId", TITLE, "date", URL, "datasetCitation"),
              CITATION,
              personal("presenter.name"),
              texts("event", "location", "format", "access"),
              TAGS),
          INTELLECTUAL_PROPERTIES,
          fields(
              texts("ipId", "type", TITLE),
              personal("assignee"),
              texts("patentNumber", "filingDate", "status", URL),
              personal("contact"),
              TAGS),
          FUNDING_RESOURCES,
          fields(
              texts(
                  "fundingId",
                  "funderName",
                  "funderProgram",
                  "grantNumber",
                  "projectTitle",
                  "startDate",
                  "endDate",
                  URL),
              TAGS));

  /** The fields of a row of the asset type, in the order of the assets document. */
  public static List<AssetRowField> of(SearchAssetType assetType) {
    return FIELDS.get(assetType);
  }

  private static AssetRowField of(String name, Kind kind) {
    return new AssetRowField(name, name, kind, false);
  }

  private static AssetRowField personal(String name) {
    return new AssetRowField(name, name, Kind.TEXT, true);
  }

  private static List<AssetRowField> texts(String... names) {
    return Stream.of(names).map(name -> of(name, Kind.TEXT)).toList();
  }

  /** One list from fields and lists of fields. */
  private static List<AssetRowField> fields(Object... parts) {
    return Stream.of(parts)
        .flatMap(part -> part instanceof List<?> list ? list.stream() : Stream.of(part))
        .map(AssetRowField.class::cast)
        .toList();
  }
}
