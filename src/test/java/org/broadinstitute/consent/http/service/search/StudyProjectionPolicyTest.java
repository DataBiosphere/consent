package org.broadinstitute.consent.http.service.search;

import static org.broadinstitute.consent.http.service.search.StudyProjection.HEADER;
import static org.broadinstitute.consent.http.service.search.StudyProjection.LIBRARY;
import static org.broadinstitute.consent.http.service.search.StudyProjection.SUBMISSION;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.DacLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Dacs;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Datasets;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.FullLibrary;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Library;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.OwnedByCaller;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Scope;
import org.broadinstitute.consent.http.models.VisibleDatasetRules.Study;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

/** The rules of docs/plans/typed-search-studies.md, sections 2, 4, and 5. */
class StudyProjectionPolicyTest {

  static Stream<Arguments> scopes() {
    return Stream.of(
        Arguments.of(new FullLibrary(), LIBRARY, Set.of(LIBRARY)),
        Arguments.of(new Library(Set.of("tag"), Set.of(), null), LIBRARY, Set.of(LIBRARY)),
        Arguments.of(new OwnedByCaller(), SUBMISSION, Set.of(LIBRARY, SUBMISSION)),
        Arguments.of(new Study(42), HEADER, Set.of(HEADER)));
  }

  @ParameterizedTest
  @MethodSource("scopes")
  void testScopePermitsOnlyItsProjections(
      Scope scope, StudyProjection byDefault, Set<StudyProjection> permitted) {
    assertEquals(byDefault, StudyProjectionPolicy.resolve(scope, null));
    for (StudyProjection projection : StudyProjection.values()) {
      String name = projection.projectionName();
      if (permitted.contains(projection)) {
        assertEquals(projection, StudyProjectionPolicy.resolve(scope, name));
      } else {
        assertThrows(
            SearchFieldException.class,
            () -> StudyProjectionPolicy.resolve(scope, name),
            () -> "%s with %s".formatted(scope, projection));
      }
    }
  }

  static Stream<Arguments> refusedScopes() {
    return Stream.of(
        Arguments.of(new Dacs(Set.of(3)), "Scope not accepted by view studies: dacIds"),
        Arguments.of(new Datasets(Set.of(10)), "Scope not accepted by view studies: datasetIds"));
  }

  /** No caller sends these scopes for studies today. */
  @ParameterizedTest
  @MethodSource("refusedScopes")
  void testScopeOfADifferentViewIsDenied(Scope scope, String message) {
    SearchFieldException e =
        assertThrows(SearchFieldException.class, () -> StudyProjectionPolicy.requireScope(scope));

    assertEquals(message, e.getMessage());
    assertThrows(SearchFieldException.class, () -> StudyProjectionPolicy.resolve(scope, null));
  }

  @ParameterizedTest
  @MethodSource("scopes")
  void testScopeOfTheViewIsAccepted(Scope scope) {
    assertDoesNotThrow(() -> StudyProjectionPolicy.requireScope(scope));
  }

  @Test
  void testDashboardScopeIsRefused() {
    Scope dashboard = new DacLibrary(Set.of(1));

    assertThrows(
        IllegalArgumentException.class, () -> StudyProjectionPolicy.requireScope(dashboard));
    assertThrows(
        IllegalArgumentException.class, () -> StudyProjectionPolicy.resolve(dashboard, null));
  }

  @Test
  void testDeniedMessageNamesTheScopeAndTheProjection() {
    Scope library = new FullLibrary();
    SearchFieldException e =
        assertThrows(
            SearchFieldException.class, () -> StudyProjectionPolicy.resolve(library, "header"));

    assertEquals("Projection not permitted for scope library: header", e.getMessage());
  }

  /** The cards do not show the custodian emails, so the library does not return them in bulk. */
  @Test
  void testPersonalFieldsMatchTheStudiesDocument() {
    assertEquals(Set.of("piName"), LIBRARY.personalFields());
    assertEquals(Set.of("piName", "dataCustodianEmail"), SUBMISSION.personalFields());
    assertEquals(Set.of("piName", "dataCustodianEmail"), HEADER.personalFields());
    List<String> library =
        List.of(
            "studyId",
            "studyName",
            "studyDescription",
            "piName",
            "species",
            "phenotype",
            "dataTypes",
            "dataUseCodes",
            "accessTypes",
            "datasetCount",
            "totalParticipants",
            "datasetIds",
            "modelCount",
            "workspaceCount");
    List<String> submission = new ArrayList<>(library);
    submission.add("dataCustodianEmail");
    assertEquals(library, LIBRARY.fields());
    assertEquals(submission, SUBMISSION.fields());
    assertEquals(
        List.of(
            "studyId",
            "studyName",
            "studyDescription",
            "dataTypes",
            "piName",
            "phenotype",
            "species",
            "dataCustodianEmail",
            "datasetCount",
            "totalParticipants"),
        HEADER.fields());
    for (StudyProjection projection : StudyProjection.values()) {
      assertTrue(projection.fields().containsAll(projection.personalFields()));
    }
  }

  /** An order by a field that the row withholds shows the field, so the sort needs the field. */
  @ParameterizedTest
  @EnumSource(StudySortKey.class)
  void testSortOnAPersonalFieldNeedsAProjectionThatReturnsIt(StudySortKey key) {
    String name = key.key();
    for (StudyProjection projection : StudyProjection.values()) {
      boolean permitted = key.personalField().map(projection.fields()::contains).orElse(true);
      if (permitted) {
        assertSame(key, StudyProjectionPolicy.requireSort(name, projection));
      } else {
        assertThrows(
            SearchFieldException.class,
            () -> StudyProjectionPolicy.requireSort(name, projection),
            () -> "%s with %s".formatted(key, projection));
      }
    }
  }

  @Test
  void testCustodianEmailSortIsDeniedOnlyInTheLibraryProjection() {
    SearchFieldException e =
        assertThrows(
            SearchFieldException.class,
            () -> StudyProjectionPolicy.requireSort("dataCustodianEmail", LIBRARY));

    assertEquals(
        "Sort key not permitted for projection library: dataCustodianEmail", e.getMessage());
    assertSame(
        StudySortKey.DATA_CUSTODIAN_EMAIL,
        StudyProjectionPolicy.requireSort("dataCustodianEmail", SUBMISSION));
    assertSame(StudySortKey.PI_NAME, StudyProjectionPolicy.requireSort("piName", LIBRARY));
    assertThrows(
        SearchFieldException.class, () -> StudyProjectionPolicy.requireSort("datasetName", HEADER));
  }
}
