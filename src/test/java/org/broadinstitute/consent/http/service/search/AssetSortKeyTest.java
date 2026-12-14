package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.SearchAssetType.BIOSPECIMENS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.CLINICAL_TRIALS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.FUNDING_RESOURCES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.INTELLECTUAL_PROPERTIES;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.MODELS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PRESENTATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.PUBLICATIONS;
import static org.broadinstitute.consent.http.service.search.SearchAssetType.WORKSPACES;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FACET;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FILTER;
import static org.broadinstitute.consent.http.service.search.SearchOperation.SORT;
import static org.broadinstitute.consent.http.service.search.SearchValueType.BOOLEAN;
import static org.broadinstitute.consent.http.service.search.SearchValueType.DATE;
import static org.broadinstitute.consent.http.service.search.SearchValueType.TEXT;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** The sort keys of docs/plans/typed-search-assets-registry.md, section 3. */
class AssetSortKeyTest {

  /** The keys of each asset type, in the order of the document. */
  private static final Map<SearchAssetType, List<String>> DOCUMENTED =
      Map.of(
          MODELS,
          List.of(
              "name",
              "studyName",
              "duosIdentifier",
              "format",
              "license",
              "maintainerName",
              "accessManagement"),
          WORKSPACES,
          List.of(
              "name", "studyName", "duosIdentifier", "platform", "description", "accessManagement"),
          BIOSPECIMENS,
          List.of(
              "studyName",
              "duosIdentifier",
              "sampleId",
              "specimenType",
              "donorId",
              "dateOfCollection"),
          CLINICAL_TRIALS,
          List.of(
              "title",
              "studyName",
              "identifier",
              "status",
              "phase",
              "interventionType",
              "sponsor",
              "startDate"),
          PUBLICATIONS,
          List.of(
              "title",
              "studyName",
              "journal",
              "publishedDate",
              "pubmedId",
              "doi",
              "access",
              "citation"),
          PRESENTATIONS,
          List.of(
              "title", "studyName", "event", "date", "location", "format", "access", "citation"),
          INTELLECTUAL_PROPERTIES,
          List.of(
              "title",
              "studyName",
              "type",
              "patentNumber",
              "assignee",
              "status",
              "filingDate",
              "contact"),
          FUNDING_RESOURCES,
          List.of(
              "studyName",
              "fundingId",
              "funderName",
              "funderProgram",
              "grantNumber",
              "projectTitle",
              "startDate"));

  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testKeysAreExactlyTheDocumentedKeys(SearchAssetType assetType) {
    assertEquals(
        DOCUMENTED.get(assetType),
        AssetSortKey.of(assetType).stream().map(AssetSortKey::key).toList());
  }

  /** Asset type, key, value type, path, personal data. Each key that is not plain row text. */
  static Stream<Arguments> specialKeys() {
    return Stream.of(
        Arguments.of(MODELS, "studyName", TEXT, "study.studyName", false),
        Arguments.of(FUNDING_RESOURCES, "studyName", TEXT, "study.studyName", false),
        Arguments.of(MODELS, "maintainerName", TEXT, "study.assets.models.maintainer.name", true),
        Arguments.of(BIOSPECIMENS, "donorId", TEXT, "study.assets.biospecimens.donorId", true),
        Arguments.of(
            INTELLECTUAL_PROPERTIES,
            "assignee",
            TEXT,
            "study.assets.intellectualProperties.assignee",
            true),
        Arguments.of(
            INTELLECTUAL_PROPERTIES,
            "contact",
            TEXT,
            "study.assets.intellectualProperties.contact",
            true),
        Arguments.of(
            BIOSPECIMENS,
            "dateOfCollection",
            DATE,
            "study.assets.biospecimens.dateOfCollection",
            false),
        Arguments.of(
            CLINICAL_TRIALS, "startDate", DATE, "study.assets.clinicalTrials.startDate", false),
        Arguments.of(
            PUBLICATIONS, "publishedDate", DATE, "study.assets.publications.publishedDate", false),
        Arguments.of(PRESENTATIONS, "date", DATE, "study.assets.presentations.date", false),
        Arguments.of(
            INTELLECTUAL_PROPERTIES,
            "filingDate",
            DATE,
            "study.assets.intellectualProperties.filingDate",
            false),
        Arguments.of(FUNDING_RESOURCES, "startDate", DATE, "study.assets.funding.startDate", false),
        Arguments.of(
            PUBLICATIONS, "citation", BOOLEAN, "study.assets.publications.citation", false),
        Arguments.of(
            PRESENTATIONS, "citation", BOOLEAN, "study.assets.presentations.citation", false),
        Arguments.of(
            MODELS, "accessManagement", TEXT, "study.assets.models.accessManagement", false),
        Arguments.of(WORKSPACES, "name", TEXT, "study.assets.workspaces.name", false));
  }

  @ParameterizedTest
  @MethodSource("specialKeys")
  void testKeyMatchesTheAssetsDocument(
      SearchAssetType assetType, String key, SearchValueType type, String path, boolean personal) {
    SearchKey found = SearchFieldRegistry.requireAssetKey(assetType, SORT, key);

    assertAll(
        () -> assertEquals(key, found.key()),
        () -> assertEquals(assetType, ((AssetSortKey) found).assetType()),
        () -> assertEquals(type, found.type()),
        () -> assertFalse(found.list()),
        () -> assertEquals(Optional.empty(), found.filterMatch()),
        () -> assertEquals(Set.of(SORT), found.operations()),
        () -> assertEquals(List.of(path), found.paths()),
        () -> assertEquals(personal, ((AssetSortKey) found).personal()));
  }

  /** Each key that the special list does not name is text of its own row, not personal data. */
  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testOtherKeysArePlainRowText(SearchAssetType assetType) {
    Set<String> special =
        Set.of(
            "studyName",
            "maintainerName",
            "donorId",
            "assignee",
            "contact",
            "dateOfCollection",
            "startDate",
            "publishedDate",
            "date",
            "filingDate",
            "citation");
    for (AssetSortKey key : AssetSortKey.of(assetType)) {
      if (!special.contains(key.key())) {
        assertEquals(TEXT, key.type(), key.key());
        assertFalse(key.personal(), key.key());
        assertEquals(
            List.of("study.assets.%s.%s".formatted(assetType.sourceList(), key.key())),
            key.paths());
      }
    }
  }

  /** A sort key of one asset type is not a sort key of a type that does not list it. */
  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testKeyOfADifferentAssetTypeIsDenied(SearchAssetType assetType) {
    for (SearchAssetType other : SearchAssetType.values()) {
      for (String key : DOCUMENTED.get(other)) {
        if (DOCUMENTED.get(assetType).contains(key)) {
          AssetSortKey found =
              (AssetSortKey) SearchFieldRegistry.requireAssetKey(assetType, SORT, key);
          assertSame(assetType, found.assetType());
        } else {
          assertDenied(assetType, SORT, key);
        }
      }
    }
  }

  /** A sort key is not a filter key or a facet key, so no bucket shows a name or a donor id. */
  @ParameterizedTest
  @EnumSource(SearchAssetType.class)
  void testSortKeyIsNotAFilterOrAFacet(SearchAssetType assetType) {
    Set<String> datasetFilters = Set.of("accessManagement");
    for (String key : DOCUMENTED.get(assetType)) {
      assertDenied(assetType, FACET, key);
      if (!datasetFilters.contains(key)) {
        assertDenied(assetType, FILTER, key);
      }
    }
  }

  /** The dataset key of the same name filters the datasets of the study. It is not the sort key. */
  @Test
  void testAccessManagementFilterIsTheDatasetKey() {
    assertSame(
        DatasetSearchKey.ACCESS_MANAGEMENT,
        SearchFieldRegistry.requireAssetKey(MODELS, FILTER, "accessManagement"));
  }

  @Test
  void testUnknownSortKeyIsDenied() {
    SearchFieldException e =
        assertThrows(
            SearchFieldException.class,
            () -> SearchFieldRegistry.requireAssetKey(MODELS, SORT, "maintainerEmail"));

    assertEquals("Unknown sort key: maintainerEmail", e.getMessage());
    for (String key : List.of("dataUse", "tags", "sex", "age", "modelFormat", "datasetName")) {
      assertDenied(MODELS, SORT, key);
      assertDenied(BIOSPECIMENS, SORT, key);
    }
    assertDenied(MODELS, SORT, null);
  }

  /** The sort keys of an asset tab are not keys of the dataset views. */
  @Test
  void testAssetSortKeyIsNotAKeyOfTheDatasetViews() {
    for (SearchView view : List.of(SearchView.DATASETS, SearchView.STUDIES)) {
      for (String key : List.of("maintainerName", "donorId", "title", "contact")) {
        assertThrows(
            SearchFieldException.class, () -> SearchFieldRegistry.require(view, SORT, key));
      }
    }
  }

  private static void assertDenied(
      SearchAssetType assetType, SearchOperation operation, String key) {
    assertThrows(
        SearchFieldException.class,
        () -> SearchFieldRegistry.requireAssetKey(assetType, operation, key));
  }
}
