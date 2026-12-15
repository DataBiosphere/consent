package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.DatasetProjection.DAC_TABLE;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.DATA_USE;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.DAC_MEMBER_ONLY;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.FULL;
import static org.broadinstitute.consent.http.service.search.DatasetRowClass.SUBMITTED_DAR_ONLY;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FACET;
import static org.broadinstitute.consent.http.service.search.SearchOperation.FILTER;
import static org.broadinstitute.consent.http.service.search.SearchOperation.SORT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** "Rows with limited fields" of docs/plans/typed-search-datasets-registry.md, section 3. */
class DatasetRowClassTest {

  private static final SearchCaller CHAIR_1_MEMBER_2 =
      new SearchCaller(
          7,
          "user@example.org",
          Set.of(UserRoles.CHAIRPERSON, UserRoles.MEMBER),
          Set.of(1, 2),
          Set.of(1),
          null);
  private static final SearchCaller ADMIN =
      new SearchCaller(8, "admin@example.org", Set.of(UserRoles.ADMIN), Set.of(), Set.of(), null);

  @Test
  void testRowOfAChairedDacIsFull() {
    assertEquals(FULL, DatasetRowClass.classify(CHAIR_1_MEMBER_2, DAC_TABLE, 1, false));
  }

  @Test
  void testRowOfAMemberDacIsLimitedInTheDacTable() {
    assertEquals(DAC_MEMBER_ONLY, DatasetRowClass.classify(CHAIR_1_MEMBER_2, DAC_TABLE, 2, false));
    assertEquals(
        DAC_MEMBER_ONLY, DatasetRowClass.classify(CHAIR_1_MEMBER_2, DAC_TABLE, null, false));
  }

  /** The Member limit removes personal fields. A projection without them has nothing to limit. */
  @Test
  void testRowOfAMemberDacIsFullInAProjectionWithoutPersonalFields() {
    assertEquals(FULL, DatasetRowClass.classify(CHAIR_1_MEMBER_2, DATA_USE, 2, false));
  }

  @Test
  void testAdminRowIsFull() {
    assertEquals(FULL, DatasetRowClass.classify(ADMIN, DAC_TABLE, 2, false));
  }

  /** The DAR grant limit comes first: no role and no DAC of the user widens such a row. */
  @Test
  void testRowWithOnlyTheDarGrantIsLimited() {
    assertEquals(SUBMITTED_DAR_ONLY, DatasetRowClass.classify(CHAIR_1_MEMBER_2, DATA_USE, 1, true));
    assertEquals(SUBMITTED_DAR_ONLY, DatasetRowClass.classify(ADMIN, DATA_USE, 2, true));
  }

  @ParameterizedTest
  @EnumSource(DatasetProjection.class)
  void testFullRowReturnsEachFieldOfTheProjection(DatasetProjection projection) {
    assertEquals(projection.fields(), FULL.returnedFields(projection));
  }

  @Test
  void testMemberRowReturnsNoPersonalField() {
    List<String> returned = DAC_MEMBER_ONLY.returnedFields(DAC_TABLE);
    Set<String> expected = new HashSet<>(DAC_TABLE.fields());
    expected.removeAll(DAC_TABLE.personalFields());

    assertEquals(expected, Set.copyOf(returned));
    assertEquals(DAC_TABLE.fields().size() - 6, returned.size());
  }

  /** The dataset page answers 404 for such a row, so no other projection returns a field of it. */
  @ParameterizedTest
  @EnumSource(DatasetProjection.class)
  void testDarGrantRowReturnsOnlyTheDataUseProjection(DatasetProjection projection) {
    List<String> expected = projection == DATA_USE ? DATA_USE.fields() : List.of();

    assertEquals(expected, SUBMITTED_DAR_ONLY.returnedFields(projection));
  }

  /** Of the dataset keys, only these read a row that the user sees through the DAR grant alone. */
  @ParameterizedTest
  @EnumSource(DatasetSearchKey.class)
  void testDarGrantRowIsReadOnlyByDataUseAndDacKeys(DatasetSearchKey key) {
    Set<DatasetSearchKey> reading =
        Set.of(
            DatasetSearchKey.DATA_USE, DatasetSearchKey.DATA_USE_MODIFIERS, DatasetSearchKey.DAC);
    for (SearchOperation operation : List.of(FILTER, FACET, SORT)) {
      boolean expected = reading.contains(key) && key.operations().contains(operation);

      assertEquals(expected, SUBMITTED_DAR_ONLY.reads(key, operation), key + " " + operation);
    }
  }

  /** No dataset key reads a personal field, so a Member row and a full row are read alike. */
  @ParameterizedTest
  @EnumSource(DatasetSearchKey.class)
  void testOtherRowsAreReadByEachPermittedOperation(DatasetSearchKey key) {
    for (SearchOperation operation : List.of(FILTER, FACET, SORT)) {
      boolean expected = key.operations().contains(operation);

      assertEquals(expected, FULL.reads(key, operation));
      assertEquals(expected, DAC_MEMBER_ONLY.reads(key, operation));
    }
    assertTrue(DAC_TABLE.personalFields().stream().noneMatch(key.paths()::contains));
  }

  /** The search fields of a limited row are not a key rule, so this method does not answer. */
  @ParameterizedTest
  @EnumSource(
      value = SearchOperation.class,
      names = {"RETURN", "SEARCH"})
  void testReadsRefusesAnOperationWithoutKeys(SearchOperation operation) {
    for (DatasetRowClass rowClass : DatasetRowClass.values()) {
      assertThrows(
          IllegalArgumentException.class, () -> rowClass.reads(DatasetSearchKey.DAC, operation));
    }
  }
}
