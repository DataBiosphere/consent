package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.DatasetRowClass.DAC_MEMBER_ONLY;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.DATASET_CREATOR_ONLY;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.FULL;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.SUBMITTED_DAR_ONLY;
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

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.service.search.AssetRowField.Kind;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** The search fields of docs/plans/typed-search-assets-registry.md, section 6. */
class AssetSearchFieldTest {

  private static final Map<SearchAssetType, List<String>> DOCUMENTED =
      Map.of(
          MODELS,
          List.of(
              "name",
              "format",
              "license",
              "cloud",
              "tags",
              "description",
              "url",
              "trainedOnDatasets",
              "maintainer.name",
              "maintainer.email",
              "duosIdentifier"),
          WORKSPACES,
          List.of(
              "name", "platform", "description", "tools", "cloud", "tags", "url", "duosIdentifier"),
          BIOSPECIMENS,
          List.of("sampleId", "specimenType", "donorId", "duosIdentifier"),
          CLINICAL_TRIALS,
          List.of(
              "title",
              "sponsor",
              "identifier",
              "registry",
              "tags",
              "interventionType",
              "phase",
              "status"),
          PUBLICATIONS,
          List.of("title", "journal", "doi", "pubmedId", "authors.name", "tags"),
          PRESENTATIONS,
          List.of("title", "event", "location", "authors", "presenter.name", "format", "tags"),
          INTELLECTUAL_PROPERTIES,
          List.of("title", "type", "assignee", "patentNumber", "status", "contact", "tags"),
          FUNDING_RESOURCES,
          List.of(
              "fundingId",
              "funderName",
              "funderProgram",
              "grantNumber",
              "projectTitle",
              "url",
              "tags"));

  /** The one search field that no row returns (DT-4503, point O4). */
  private static final String NOT_RETURNED = "study.assets.presentations.authors";

  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testFieldsAreExactlyTheDocumentedFields(SearchAssetType assetType) {
    String prefix = "study.assets." + assetType.sourceList() + ".";

    assertEquals(
        DOCUMENTED.get(assetType).stream().map(prefix::concat).toList(),
        AssetSearchField.of(assetType).stream().map(AssetSearchField::path).toList());
  }

  /**
   * A search reads a text of a row field, never an object or an entry as a whole. The search and
   * the row agree on what is personal data.
   */
  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testEachFieldIsATextThatTheRowReturns(SearchAssetType assetType) {
    Map<String, AssetRowField> rowFields =
        AssetRowField.of(assetType).stream()
            .collect(Collectors.toMap(AssetRowField::source, field -> field));
    for (AssetSearchField field : AssetSearchField.of(assetType)) {
      if (field.path().equals(NOT_RETURNED)) {
        assertTrue(field.personal());
        continue;
      }
      AssetRowField rowField = rowFields.get(field.field());
      Set<Kind> kinds = Set.of(Kind.TEXT, Kind.TEXTS);
      if (rowField == null && field.field().endsWith(".name")) {
        rowField = rowFields.get(field.field().substring(0, field.field().length() - 5));
        kinds = Set.of(Kind.NAMES);
      }
      assertNotNull(rowField, field.path());
      assertTrue(kinds.contains(rowField.kind()), field.path());
      assertEquals(rowField.personal(), field.personal(), field.path());
    }
  }

  @Test
  void testNoFieldReadsThePersonalDataThatNoPageShows() {
    List<String> denied =
        List.of(
            ".sex",
            ".age",
            ".race",
            ".countryOfOrigin",
            ".extractedDiagnoses",
            ".orcId",
            "presenter.email");
    for (AssetSearchField field : AssetSearchField.all()) {
      assertTrue(denied.stream().noneMatch(field.path()::endsWith), field.path());
    }
  }

  @Test
  void testPersonalFieldsAreExactlyThoseOfTheDocument() {
    assertEquals(
        Set.of(
            "study.assets.models.maintainer.name",
            "study.assets.models.maintainer.email",
            "study.assets.biospecimens.donorId",
            "study.assets.publications.authors.name",
            "study.assets.presentations.authors",
            "study.assets.presentations.presenter.name",
            "study.assets.intellectualProperties.assignee",
            "study.assets.intellectualProperties.contact"),
        AssetSearchField.all().stream()
            .filter(AssetSearchField::personal)
            .map(AssetSearchField::path)
            .collect(Collectors.toSet()));
  }

  /** A row with limited fields returns no asset field, so no asset field matches it. */
  @Test
  void testOnlyAFullRowMatchesTheAssetFields() {
    assertTrue(FULL.searchFields().containsAll(AssetSearchField.all()));
    assertEquals(58, AssetSearchField.all().size());
    for (DatasetRowClass limited :
        List.of(DAC_MEMBER_ONLY, SUBMITTED_DAR_ONLY, DATASET_CREATOR_ONLY)) {
      for (SearchTextField field : limited.searchFields()) {
        assertFalse(field instanceof AssetSearchField, field.path());
        assertFalse(field.path().startsWith("study.assets"), field.path());
      }
    }
  }
}
