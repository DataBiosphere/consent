package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.DatasetProjection.DAC_TABLE;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.DATA_USE;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.DETAIL;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.LIBRARY;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.SELECTION;
import static org.broadinstitute.consent.http.service.search.DatasetProjection.SUBMISSION;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** The rules of docs/plans/typed-search-datasets-registry.md, sections 4 and 5. */
class DatasetProjectionPolicyTest {

  private static final SearchCaller RESEARCHER =
      caller(Set.of(UserRoles.RESEARCHER), Set.of(), Set.of());
  private static final SearchCaller ADMIN = caller(Set.of(UserRoles.ADMIN), Set.of(), Set.of());

  /** Chairs DAC 1 and is only a Member of DAC 2. */
  private static final SearchCaller CHAIR_1_MEMBER_2 =
      caller(Set.of(UserRoles.CHAIRPERSON, UserRoles.MEMBER), Set.of(1, 2), Set.of(1));

  private static SearchCaller caller(Set<UserRoles> roles, Set<Integer> dacs, Set<Integer> chairs) {
    return new SearchCaller(7, "user@example.org", roles, dacs, chairs, null);
  }

  static Stream<Arguments> scopes() {
    return Stream.of(
        Arguments.of(RESEARCHER, new SearchScope.Library(null), LIBRARY, Set.of(LIBRARY)),
        Arguments.of(RESEARCHER, new SearchScope.Library("broad"), LIBRARY, Set.of(LIBRARY)),
        Arguments.of(ADMIN, new SearchScope.Library(null), LIBRARY, Set.of(LIBRARY)),
        Arguments.of(ADMIN, new SearchScope.OwnedByMe(), SUBMISSION, Set.of(LIBRARY, SUBMISSION)),
        Arguments.of(RESEARCHER, new SearchScope.Study(42), LIBRARY, Set.of(LIBRARY, SELECTION)),
        Arguments.of(
            RESEARCHER, new SearchScope.Datasets(List.of(10)), DATA_USE, Set.of(DATA_USE, DETAIL)),
        Arguments.of(
            RESEARCHER, new SearchScope.Datasets(List.of(10, 11)), DATA_USE, Set.of(DATA_USE)),
        Arguments.of(ADMIN, new SearchScope.Datasets(List.of(10, 11)), DATA_USE, Set.of(DATA_USE)),
        Arguments.of(
            CHAIR_1_MEMBER_2,
            new SearchScope.Dacs(List.of(1, 2)),
            DAC_TABLE,
            Set.of(DAC_TABLE, DATA_USE)),
        Arguments.of(
            CHAIR_1_MEMBER_2,
            new SearchScope.Dacs(List.of(1)),
            DAC_TABLE,
            Set.of(DAC_TABLE, DATA_USE)),
        Arguments.of(
            CHAIR_1_MEMBER_2, new SearchScope.Dacs(List.of(2)), DATA_USE, Set.of(DATA_USE)),
        Arguments.of(
            ADMIN, new SearchScope.Dacs(List.of(9)), DAC_TABLE, Set.of(DAC_TABLE, DATA_USE)),
        Arguments.of(
            RESEARCHER,
            new SearchScope.DatasetIdentifiers(List.of("DUOS-000123")),
            DATA_USE,
            Set.of(DATA_USE, DETAIL)),
        Arguments.of(
            RESEARCHER,
            new SearchScope.DatasetIdentifiers(List.of("DUOS-000123", "DUOS-000124")),
            DATA_USE,
            Set.of(DATA_USE)),
        // The one-id rule counts the ids as sent, so a repeated id is two.
        Arguments.of(
            RESEARCHER, new SearchScope.Datasets(List.of(10, 10)), DATA_USE, Set.of(DATA_USE)));
  }

  @ParameterizedTest
  @MethodSource("scopes")
  void testScopePermitsOnlyItsProjections(
      SearchCaller caller,
      SearchScope scope,
      DatasetProjection byDefault,
      Set<DatasetProjection> permitted) {
    assertEquals(byDefault, DatasetProjectionPolicy.resolve(caller, scope, null));
    for (DatasetProjection projection : DatasetProjection.values()) {
      String name = projection.projectionName();
      if (permitted.contains(projection)) {
        assertEquals(projection, DatasetProjectionPolicy.resolve(caller, scope, name));
      } else {
        assertThrows(
            SearchFieldException.class,
            () -> DatasetProjectionPolicy.resolve(caller, scope, name),
            () -> "%s with %s".formatted(scope, projection));
      }
    }
  }

  @Test
  void testDeniedMessageNamesTheScopeAndTheProjection() {
    SearchScope library = new SearchScope.Library(null);
    SearchScope study = new SearchScope.Study(42);
    SearchFieldException notPermitted =
        assertThrows(
            SearchFieldException.class,
            () -> DatasetProjectionPolicy.resolve(RESEARCHER, library, "dacTable"));
    SearchFieldException unknown =
        assertThrows(
            SearchFieldException.class,
            () -> DatasetProjectionPolicy.resolve(RESEARCHER, study, "DacTable"));

    assertEquals("Projection not permitted for scope library: dacTable", notPermitted.getMessage());
    assertEquals("Projection not permitted for scope studyId: DacTable", unknown.getMessage());
  }

  @Test
  void testDacTableNamesTheRoleForACallerWhoCannotChair() {
    SearchCaller member = caller(Set.of(UserRoles.MEMBER), Set.of(2), Set.of());
    SearchScope dacs = new SearchScope.Dacs(List.of(2));
    SearchFieldException byRole =
        assertThrows(
            SearchFieldException.class,
            () -> DatasetProjectionPolicy.resolve(member, dacs, "dacTable"));
    SearchFieldException byDac =
        assertThrows(
            SearchFieldException.class,
            () -> DatasetProjectionPolicy.resolve(CHAIR_1_MEMBER_2, dacs, "dacTable"));

    assertEquals("Projection not permitted for the role: dacTable", byRole.getMessage());
    assertEquals("Projection not permitted for scope dacIds: dacTable", byDac.getMessage());
  }

  @Test
  void testDetailMessageNamesTheScopeOfTheRequest() {
    SearchScope identifiers = new SearchScope.DatasetIdentifiers(List.of("DUOS-1", "DUOS-2"));
    SearchFieldException e =
        assertThrows(
            SearchFieldException.class,
            () -> DatasetProjectionPolicy.resolve(RESEARCHER, identifiers, "detail"));

    assertEquals("Projection not permitted for scope datasetIdentifiers: detail", e.getMessage());
  }

  static Stream<Arguments> personalFields() {
    return Stream.of(
        Arguments.of(LIBRARY, Set.of()),
        Arguments.of(SELECTION, Set.of()),
        Arguments.of(DATA_USE, Set.of()),
        Arguments.of(SUBMISSION, Set.of("createUserDisplayName", "study.dataCustodianEmail")),
        Arguments.of(DETAIL, Set.of("study.piName", "study.dataCustodianEmail")),
        Arguments.of(
            DAC_TABLE,
            Set.of(
                "createUserDisplayName",
                "submitter.displayName",
                "dac.dacEmail",
                "study.piName",
                "study.dataCustodianEmail",
                "study.dataSubmitterEmail")));
  }

  @ParameterizedTest
  @MethodSource("personalFields")
  void testPersonalFieldsMatchTheRegistryDocument(
      DatasetProjection projection, Set<String> expected) {
    assertEquals(expected, projection.personalFields());
    assertTrue(projection.fields().containsAll(expected));
  }

  /** No projection returns a free-form map or a whole user object: each field is a named leaf. */
  @ParameterizedTest
  @EnumSource(DatasetProjection.class)
  void testProjectionReturnsNoMapAndNoUserObject(DatasetProjection projection) {
    Set<String> refused = Set.of("data", "study.data", "submitter", "updateUser", "study", "dac");
    assertTrue(projection.fields().stream().noneMatch(refused::contains));
    assertTrue(projection.fields().stream().noneMatch(field -> field.startsWith("updateUser")));
    assertEquals(projection.fields().size(), Set.copyOf(projection.fields()).size());
  }

  @Test
  void testSubmissionAddsThreeFieldsToLibrary() {
    assertEquals(LIBRARY.fields().size() + 3, SUBMISSION.fields().size());
    assertTrue(SUBMISSION.fields().containsAll(LIBRARY.fields()));
    assertTrue(SUBMISSION.fields().contains("deletable"));
  }

  @Test
  void testProjectionNamesAreThoseOfTheDocument() {
    assertEquals(
        Set.of("library", "submission", "dacTable", "dataUse", "selection", "detail"),
        Set.copyOf(
            Arrays.stream(DatasetProjection.values())
                .map(DatasetProjection::projectionName)
                .toList()));
    assertEquals(6, EnumSet.allOf(DatasetProjection.class).size());
  }
}
