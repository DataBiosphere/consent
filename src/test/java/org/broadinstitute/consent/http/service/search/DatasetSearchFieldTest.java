package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.DatasetRowClass.DAC_MEMBER_ONLY;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.FULL;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.SUBMITTED_DAR_ONLY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The search fields of docs/plans/typed-search-datasets-registry.md, section 2, and of
 * docs/plans/typed-search-studies.md, section 3, with the row rules of the datasets registry,
 * section 3.
 */
class DatasetSearchFieldTest {

  private static final Set<String> PERSONAL = Set.of("study.piName", "study.dataCustodianEmail");

  private static Set<String> paths(Set<? extends SearchTextField> fields) {
    return fields.stream().map(SearchTextField::path).collect(Collectors.toSet());
  }

  /** A field added to the code without a row in the documents fails here. */
  @Test
  void testSearchFieldsAreExactlyTheDocumentedFields() {
    Set<String> documented =
        Set.of(
            "datasetName",
            "datasetIdentifier",
            "dataLocation",
            "dataUse.primary.code",
            "dataUse.secondary.code",
            "study.description",
            "study.studyName",
            "study.species",
            "study.piName",
            "study.dataCustodianEmail",
            "study.dataTypes",
            "dac.dacName",
            "study.phenotype",
            "study.data.tags");

    assertEquals(documented, paths(EnumSet.allOf(DatasetSearchField.class)));
    assertEquals(documented.size(), DatasetSearchField.values().length);
  }

  @Test
  void testPersonalSearchFieldsAreThePiNameAndTheCustodianEmail() {
    Set<String> personal =
        Arrays.stream(DatasetSearchField.values())
            .filter(DatasetSearchField::personal)
            .map(DatasetSearchField::path)
            .collect(Collectors.toSet());

    assertEquals(PERSONAL, personal);
  }

  /**
   * The search reads one named list of the free-form study map, and no map as a whole. A new key of
   * a registration thus does not become a search field.
   */
  @ParameterizedTest
  @EnumSource(DatasetSearchField.class)
  void testSearchFieldIsNotAFreeFormMap(DatasetSearchField field) {
    assertFalse(Set.of("data", "study.data", "study.assets").contains(field.path()));
    assertFalse(field.path().startsWith("data."));
    assertEquals(
        field.path().startsWith("study.data."),
        field == DatasetSearchField.STUDY_TAGS,
        field.path());
  }

  /**
   * Today the search matches the two personal fields in each scope (DT-4503, point O4). A full row
   * also matches the search fields of each asset type.
   */
  @Test
  void testFullRowIsSearchedOnEachField() {
    Set<SearchTextField> expected = new HashSet<>(EnumSet.allOf(DatasetSearchField.class));
    expected.addAll(AssetSearchField.all());

    assertEquals(expected, FULL.searchFields());
  }

  @Test
  void testMemberRowIsNotSearchedOnAPersonalField() {
    Set<String> searched = paths(DAC_MEMBER_ONLY.searchFields());
    Set<String> expected = paths(EnumSet.allOf(DatasetSearchField.class));
    expected.removeAll(PERSONAL);

    assertEquals(expected, searched);
    assertTrue(DatasetProjection.DAC_TABLE.personalFields().stream().noneMatch(searched::contains));
  }

  @Test
  void testDarGrantRowIsSearchedOnlyOnTheFieldsItReturns() {
    assertEquals(
        Set.of("dataUse.primary.code", "dataUse.secondary.code", "dac.dacName"),
        paths(SUBMITTED_DAR_ONLY.searchFields()));
  }

  /** A search can thus not show a field of a row that the row does not return. */
  @ParameterizedTest
  @EnumSource(
      value = DatasetRowClass.class,
      names = {"DAC_MEMBER_ONLY", "SUBMITTED_DAR_ONLY"})
  void testLimitedRowIsNotSearchedOnAFieldThatItWithholds(DatasetRowClass rowClass) {
    DatasetProjection projection =
        rowClass == DAC_MEMBER_ONLY ? DatasetProjection.DAC_TABLE : DatasetProjection.DATA_USE;
    Set<String> withheld =
        projection.fields().stream()
            .filter(field -> !rowClass.returnedFields(projection).contains(field))
            .collect(Collectors.toSet());

    assertTrue(paths(rowClass.searchFields()).stream().noneMatch(withheld::contains));
    assertFalse(paths(rowClass.searchFields()).stream().anyMatch(PERSONAL::contains));
  }
}
