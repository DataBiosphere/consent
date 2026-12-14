package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchAssetType.BIOSPECIMENS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.CLINICAL_TRIALS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.FUNDING_RESOURCES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.INTELLECTUAL_PROPERTIES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.MODELS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PRESENTATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PUBLICATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.WORKSPACES;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.service.search.AssetRowField.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The row fields of docs/plans/typed-search-assets-registry.md, section 2. */
class AssetRowFieldTest {

  private static final Map<SearchAssetType, List<String>> DOCUMENTED =
      Map.of(
          MODELS,
          List.of(
              "modelId",
              "duosIdentifier",
              "name",
              "description",
              "url",
              "format",
              "license",
              "cloud",
              "trainedOnDatasets",
              "maintainer.name",
              "maintainer.email",
              "tags",
              "accessManagement",
              "dataUse"),
          WORKSPACES,
          List.of(
              "workspaceId",
              "duosIdentifier",
              "name",
              "platform",
              "url",
              "description",
              "tools",
              "cloud",
              "tags",
              "accessManagement",
              "dataUse"),
          BIOSPECIMENS,
          List.of(
              "biospecimenId",
              "sampleId",
              "duosIdentifier",
              "donorId",
              "specimenType",
              "preservationMethod",
              "preservationDetails",
              "dateOfCollection",
              "postMortemInterval.value",
              "postMortemInterval.unit",
              "pathology",
              "organization",
              "sourceSite",
              "optionalDataUse"),
          CLINICAL_TRIALS,
          List.of(
              "clinicalTrialId",
              "title",
              "registry",
              "identifier",
              "status",
              "sponsor",
              "startDate",
              "endDate",
              "interventionType",
              "description",
              "phase",
              "url",
              "tags"),
          PUBLICATIONS,
          List.of(
              "publicationId",
              "title",
              "pubmedId",
              "publishedDate",
              "authors",
              "bibliographicCitation",
              "datasetCitation",
              "citation",
              "journal",
              "doi",
              "url",
              "access",
              "tags"),
          PRESENTATIONS,
          List.of(
              "presentationId",
              "title",
              "date",
              "url",
              "datasetCitation",
              "citation",
              "presenter.name",
              "event",
              "location",
              "format",
              "access",
              "tags"),
          INTELLECTUAL_PROPERTIES,
          List.of(
              "ipId",
              "type",
              "title",
              "assignee",
              "patentNumber",
              "filingDate",
              "status",
              "url",
              "contact",
              "tags"),
          FUNDING_RESOURCES,
          List.of(
              "fundingId",
              "funderName",
              "funderProgram",
              "grantNumber",
              "projectTitle",
              "startDate",
              "endDate",
              "url",
              "tags"));

  /** The schema file of each asset type, in src/main/resources/assets/schemas. */
  private static final Map<SearchAssetType, String> SCHEMAS =
      Map.of(
          MODELS, "AiModel",
          WORKSPACES, "Workspace",
          BIOSPECIMENS, "Biospecimen",
          CLINICAL_TRIALS, "ClinicalTrial",
          PUBLICATIONS, "Publication",
          PRESENTATIONS, "Presentation",
          INTELLECTUAL_PROPERTIES, "IntellectualProperty",
          FUNDING_RESOURCES, "FundingResource");

  /** The fields that consent adds to an entry. The schema of the entry does not list them. */
  private static final Set<String> ADDED_BY_CONSENT =
      Set.of("duosIdentifier", "accessManagement", "dataUseSummary");

  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testFieldsAreExactlyTheDocumentedFields(SearchAssetType assetType) {
    assertEquals(DOCUMENTED.get(assetType), names(assetType));
  }

  /** The personal data that no page shows is in no row (option A of DT-4503). */
  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testRowHasNoPersonalDataThatNoPageShows(SearchAssetType assetType) {
    Set<String> denied =
        Set.of(
            "sex",
            "age",
            "race",
            "countryOfOrigin",
            "extractedDiagnoses",
            "authors.orcId",
            "presenter.email",
            "presenter",
            "maintainer",
            "studyId");
    for (AssetRowField field : AssetRowField.of(assetType)) {
      assertFalse(denied.contains(field.name()), field.name());
      assertFalse(denied.contains(field.source()), field.source());
    }
    assertFalse(names(PRESENTATIONS).contains("authors"));
    assertFalse(names(BIOSPECIMENS).contains("postMortemInterval"));
  }

  @Test
  void testPersonalFieldsAreExactlyThoseThatAPageShows() {
    Set<String> personal =
        Arrays.stream(SearchAssetType.values())
            .flatMap(
                assetType ->
                    AssetRowField.of(assetType).stream()
                        .filter(AssetRowField::personal)
                        .map(field -> assetType.typeName() + "." + field.name()))
            .collect(Collectors.toSet());

    assertEquals(
        Set.of(
            "models.maintainer.name",
            "models.maintainer.email",
            "biospecimens.donorId",
            "publications.authors",
            "presentations.presenter.name",
            "intellectual_properties.assignee",
            "intellectual_properties.contact"),
        personal);
  }

  /** The kind of each field that is not a text. */
  @Test
  void testKindsThatAreNotText() {
    Map<String, Kind> expected =
        Map.ofEntries(
            Map.entry("modelId", Kind.INTEGER),
            Map.entry("workspaceId", Kind.INTEGER),
            Map.entry("biospecimenId", Kind.INTEGER),
            Map.entry("postMortemInterval.value", Kind.NUMBER),
            Map.entry("citation", Kind.BOOLEAN),
            Map.entry("cloud", Kind.TEXTS),
            Map.entry("tools", Kind.TEXTS),
            Map.entry("tags", Kind.TEXTS),
            Map.entry("trainedOnDatasets", Kind.TEXTS),
            Map.entry("accessManagement", Kind.ACCESS_MANAGEMENT),
            Map.entry("dataUse", Kind.DATA_USE),
            Map.entry("authors", Kind.NAMES));
    for (SearchAssetType assetType : SearchAssetType.values()) {
      for (AssetRowField field : AssetRowField.of(assetType)) {
        assertEquals(expected.getOrDefault(field.name(), Kind.TEXT), field.kind(), field.name());
      }
    }
  }

  /** The data use of a row is the summary that consent derives, not the stored data use. */
  @Test
  void testDataUseReadsTheDerivedSummary() {
    for (SearchAssetType assetType : SearchAssetType.values()) {
      for (AssetRowField field : AssetRowField.of(assetType)) {
        assertEquals(
            field.name().equals("dataUse") ? "dataUseSummary" : field.name(), field.source());
      }
    }
  }

  /** Each row field is a property of the schema of its asset type, or a field consent adds. */
  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testEachFieldIsInTheSchemaOfTheAssetType(SearchAssetType assetType) throws IOException {
    String schema = schema(assetType);
    for (AssetRowField field : AssetRowField.of(assetType)) {
      String property = field.source().split("\\.")[0];
      if (!ADDED_BY_CONSENT.contains(property)) {
        assertTrue(schema.contains("\n  " + property + ":\n"), property);
      }
    }
  }

  /**
   * The order of a page shows the values of the sort field. Each sort key thus reads a field that
   * the row returns, and the two agree on what is personal data.
   */
  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testEachSortKeyReadsAReturnedField(SearchAssetType assetType) {
    String prefix = "study.assets." + assetType.sourceList() + ".";
    Map<String, AssetRowField> bySource =
        AssetRowField.of(assetType).stream()
            .collect(Collectors.toMap(AssetRowField::source, field -> field));
    for (AssetSortKey key : AssetSortKey.of(assetType)) {
      String path = key.paths().getFirst();
      if (!path.equals("study.studyName")) {
        AssetRowField field = bySource.get(path.substring(prefix.length()));
        assertNotNull(field, key.key());
        assertEquals(field.personal(), key.personal(), key.key());
      }
    }
  }

  private static List<String> names(SearchAssetType assetType) {
    return AssetRowField.of(assetType).stream().map(AssetRowField::name).toList();
  }

  private static String schema(SearchAssetType assetType) throws IOException {
    String file = "assets/schemas/" + SCHEMAS.get(assetType) + ".yaml";
    try (InputStream in = AssetRowFieldTest.class.getClassLoader().getResourceAsStream(file)) {
      assertNotNull(in, file);
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }
}
