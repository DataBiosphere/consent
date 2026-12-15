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
import static org.broadinstitute.consent.http.service.search.SearchOperation.FACET;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FILTER;
import static org.broadinstitute.consent.http.service.search.SearchValueType.DATE;
import static org.broadinstitute.consent.http.service.search.SearchValueType.NUMBER;
import static org.broadinstitute.consent.http.service.search.SearchValueType.TEXT;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** The keys of docs/plans/typed-search-assets-registry.md, sections 4 and 5. */
class AssetFilterKeyTest {

  /** Key, asset type, value type, list, match, facet, row fields. */
  static Stream<Arguments> keys() {
    return Stream.of(
        row("modelFormat", MODELS, TEXT, false, CONTAINS, true, "format"),
        row("modelLicense", MODELS, TEXT, false, CONTAINS, true, "license"),
        row("modelCloud", MODELS, TEXT, true, CONTAINS, true, "cloud"),
        row("modelTags", MODELS, TEXT, true, CONTAINS, true, "tags"),
        row("modelAccessManagement", MODELS, TEXT, false, ONE_OF, true, "accessManagement"),
        row("modelDataUse", MODELS, TEXT, true, ONE_OF, true, "dataUseSummary.primary.code"),
        row(
            "modelDataUseModifiers",
            MODELS,
            TEXT,
            true,
            ONE_OF,
            true,
            "dataUseSummary.secondary.code"),
        row("workspaceTools", WORKSPACES, TEXT, true, CONTAINS, true, "tools"),
        row("workspacePlatform", WORKSPACES, TEXT, false, CONTAINS, true, "platform"),
        row("workspaceCloud", WORKSPACES, TEXT, true, CONTAINS, true, "cloud"),
        row("workspaceAccessManagement", WORKSPACES, TEXT, false, ONE_OF, true, "accessManagement"),
        row(
            "workspaceDataUse",
            WORKSPACES,
            TEXT,
            true,
            ONE_OF,
            true,
            "dataUseSummary.primary.code"),
        row(
            "workspaceDataUseModifiers",
            WORKSPACES,
            TEXT,
            true,
            ONE_OF,
            true,
            "dataUseSummary.secondary.code"),
        row("biospecimenType", BIOSPECIMENS, TEXT, false, ONE_OF, false, "specimenType"),
        row(
            "biospecimenPostMortemIntervalUnit",
            BIOSPECIMENS,
            TEXT,
            false,
            ONE_OF,
            false,
            "postMortemInterval.unit"),
        row(
            "biospecimenPostMortemInterval",
            BIOSPECIMENS,
            NUMBER,
            false,
            RANGE,
            false,
            "postMortemInterval.value"),
        row(
            "biospecimenCollectionDate",
            BIOSPECIMENS,
            DATE,
            false,
            RANGE,
            false,
            "dateOfCollection"),
        row("biospecimenDataUse", BIOSPECIMENS, TEXT, false, CONTAINS, true, "optionalDataUse"),
        row("clinicalTrialStatus", CLINICAL_TRIALS, TEXT, false, ONE_OF, false, "status"),
        row("clinicalTrialPhase", CLINICAL_TRIALS, TEXT, false, ONE_OF, false, "phase"),
        row(
            "clinicalTrialInterventionType",
            CLINICAL_TRIALS,
            TEXT,
            false,
            CONTAINS,
            false,
            "interventionType"),
        row("clinicalTrialRegistry", CLINICAL_TRIALS, TEXT, false, CONTAINS, true, "registry"),
        row(
            "clinicalTrialDates",
            CLINICAL_TRIALS,
            DATE,
            false,
            RANGE,
            false,
            "startDate",
            "endDate"),
        row("publicationJournal", PUBLICATIONS, TEXT, false, ONE_OF, true, "journal"),
        row("publicationAccess", PUBLICATIONS, TEXT, false, ONE_OF, true, "access"),
        row("publicationPublishedDate", PUBLICATIONS, DATE, false, RANGE, false, "publishedDate"),
        row("presentationEvent", PRESENTATIONS, TEXT, false, ONE_OF, true, "event"),
        row("presentationFormat", PRESENTATIONS, TEXT, false, ONE_OF, true, "format"),
        row("presentationAccess", PRESENTATIONS, TEXT, false, ONE_OF, true, "access"),
        row("presentationDate", PRESENTATIONS, DATE, false, RANGE, false, "date"),
        row("ipType", INTELLECTUAL_PROPERTIES, TEXT, false, ONE_OF, true, "type"),
        row("ipStatus", INTELLECTUAL_PROPERTIES, TEXT, false, ONE_OF, true, "status"),
        row("ipFiledDate", INTELLECTUAL_PROPERTIES, DATE, false, RANGE, false, "filingDate"),
        row("fundingFunderName", FUNDING_RESOURCES, TEXT, false, ONE_OF, true, "funderName"),
        row("fundingDate", FUNDING_RESOURCES, DATE, false, RANGE, false, "startDate", "endDate"));
  }

  private static Arguments row(
      String key,
      SearchAssetType assetType,
      SearchValueType type,
      boolean list,
      SearchFilterMatch match,
      boolean facet,
      String... rowFields) {
    return Arguments.of(key, assetType, type, list, match, facet, List.of(rowFields));
  }

  @ParameterizedTest
  @MethodSource("keys")
  void testKeyMatchesTheAssetsDocument(
      String key,
      SearchAssetType assetType,
      SearchValueType type,
      boolean list,
      SearchFilterMatch match,
      boolean facet,
      List<String> rowFields) {
    AssetFilterKey found =
        Arrays.stream(AssetFilterKey.values())
            .filter(candidate -> candidate.key().equals(key))
            .findFirst()
            .orElseThrow();
    String prefix = "study.assets." + assetType.sourceList() + ".";

    assertAll(
        () -> assertEquals(key, found.key()),
        () -> assertEquals(assetType, found.assetType()),
        () -> assertTrue(found.rowFilterOf(assetType)),
        () -> assertEquals(type, found.type()),
        () -> assertEquals(list, found.list()),
        () -> assertEquals(Optional.of(match), found.filterMatch()),
        () -> assertEquals(facet ? Set.of(FILTER, FACET) : Set.of(FILTER), found.operations()),
        () -> assertEquals(rowFields.stream().map(prefix::concat).toList(), found.paths()));
  }

  /** A key added to the code without a row in the document fails here. */
  @Test
  void testKeysAreExactlyTheDocumentedKeys() {
    Set<String> documented =
        keys().map(arguments -> (String) arguments.get()[0]).collect(Collectors.toSet());
    Set<String> registered =
        Arrays.stream(AssetFilterKey.values()).map(AssetFilterKey::key).collect(Collectors.toSet());

    assertEquals(35, documented.size());
    assertEquals(documented, registered);
  }

  /** The personal data of the asset rows (assets document, section 7). No filter reads it. */
  @ParameterizedTest
  @EnumSource(AssetFilterKey.class)
  void testKeyReadsNoPersonalData(AssetFilterKey key) {
    List<String> personal =
        List.of(
            ".maintainer",
            ".donorId",
            ".sex",
            ".age",
            ".race",
            ".countryOfOrigin",
            ".extractedDiagnoses",
            ".authors",
            ".presenter",
            ".contact",
            ".assignee");

    assertTrue(
        key.paths().stream().noneMatch(path -> personal.stream().anyMatch(path::contains)),
        key.key());
  }

  @Test
  void testAssetTypeNamesAreThoseOfTheDocument() {
    assertEquals(
        List.of(
            "models",
            "workspaces",
            "biospecimens",
            "clinical_trials",
            "publications",
            "presentations",
            "intellectual_properties",
            "funding_resources"),
        Arrays.stream(SearchAssetType.values()).map(SearchAssetType::typeName).toList());
    assertEquals(
        List.of(
            "models",
            "workspaces",
            "biospecimens",
            "clinicalTrials",
            "publications",
            "presentations",
            "intellectualProperties",
            "funding"),
        Arrays.stream(SearchAssetType.values()).map(SearchAssetType::sourceList).toList());
  }
}
