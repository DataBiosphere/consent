package org.broadinstitute.consent.http.models;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.models.PublicationCheck.Disagreement;
import org.broadinstitute.consent.http.models.PublicationCheck.DocumentScan;
import org.broadinstitute.consent.http.models.PublicationCheck.IndexState;
import org.junit.jupiter.api.Test;

class PublicationCheckTest {

  private static final DocumentScan EMPTY_SCAN = new DocumentScan(List.of(), null);

  private static IndexState state(int datasetId, boolean indexed, boolean confirmed) {
    return new IndexState(datasetId, indexed, confirmed, false);
  }

  @Test
  void listsNothingWhenTheThreeStatesAgree() {
    PublicationCheck check =
        PublicationCheck.of(
            new DocumentScan(List.of("1", "1"), null),
            List.of(state(1, true, true), new IndexState(2, false, false, true)));

    assertTrue(check.complete());
    assertEquals(Map.of(), check.disagreements());
    assertEquals(1, check.documents());
  }

  @Test
  void listsADatasetWithNoDateOrDocumentUnlessAnAdminRemovedIt() {
    PublicationCheck check =
        PublicationCheck.of(
            EMPTY_SCAN, List.of(state(1, false, false), new IndexState(2, false, false, true)));

    assertEquals(Map.of(Disagreement.NEVER_PUBLISHED, List.of(1)), check.disagreements());
  }

  @Test
  void classifiesEachDatasetWithoutADocument() {
    PublicationCheck check =
        PublicationCheck.of(
            EMPTY_SCAN,
            List.of(
                state(3, true, false),
                state(1, true, false),
                state(2, true, true),
                state(4, false, true)));

    assertEquals(
        Map.of(
            Disagreement.INDEXED_WITHOUT_DOCUMENT, List.of(1, 3),
            Disagreement.CONFIRMED_WITHOUT_DOCUMENT, List.of(2),
            Disagreement.CONFIRMED_WITHOUT_INDEXED_DATE, List.of(4)),
        check.disagreements());
  }

  @Test
  void classifiesEachDocumentThatDisagrees() {
    PublicationCheck check =
        PublicationCheck.of(
            new DocumentScan(List.of("1", "2", "3", "9"), null),
            List.of(state(1, true, false), state(2, false, false), state(3, false, true)));

    assertEquals(
        Map.of(
            Disagreement.DOCUMENT_NOT_CONFIRMED, List.of(1),
            Disagreement.DOCUMENT_WITHOUT_INDEXED_DATE, List.of(2, 3),
            Disagreement.DOCUMENT_WITHOUT_DATASET, List.of(9)),
        check.disagreements());
  }

  @Test
  void reportsADocumentIdThatIsNotADatasetIdApart() {
    PublicationCheck check =
        PublicationCheck.of(
            new DocumentScan(List.of("abc", "-1", "9999999999", "01", ""), null),
            List.of(state(1, true, true)));

    assertEquals(List.of("", "-1", "01", "9999999999", "abc"), check.otherDocumentIds());
    assertEquals(
        Map.of(Disagreement.CONFIRMED_WITHOUT_DOCUMENT, List.of(1)), check.disagreements());
  }

  @Test
  void anIncompleteScanListsNoDisagreementUnlikeAnEmptyIndex() {
    List<IndexState> states = List.of(state(1, true, true));

    PublicationCheck incomplete =
        PublicationCheck.of(new DocumentScan(List.of(), "An Elasticsearch shard failed"), states);
    PublicationCheck empty = PublicationCheck.of(EMPTY_SCAN, states);

    assertFalse(incomplete.complete());
    assertEquals("An Elasticsearch shard failed", incomplete.problem());
    assertEquals(Map.of(), incomplete.disagreements());
    assertTrue(empty.complete());
    assertEquals(
        Map.of(Disagreement.CONFIRMED_WITHOUT_DOCUMENT, List.of(1)), empty.disagreements());
  }
}
