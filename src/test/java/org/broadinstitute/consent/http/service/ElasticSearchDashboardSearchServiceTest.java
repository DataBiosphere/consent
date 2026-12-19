package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.broadinstitute.consent.http.models.User;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class ElasticSearchDashboardSearchServiceTest {

  private static final String COUNTS =
      "\"hits\":{\"total\":{\"value\":0},\"hits\":[]},"
          + "\"aggregations\":{\"total_studies\":{\"value\":1},"
          + "\"datasets_count\":{\"doc_count\":1},\"studies\":{\"buckets\":[]}}";

  @Mock private ElasticSearchService es;
  @Mock private User user;

  private void respond(String body) throws IOException {
    when(user.hasAnyUserRole(any())).thenReturn(true);
    when(es.searchDatasetsStream(anyString()))
        .thenReturn(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
  }

  @Test
  void theReplayServiceRejectsATimedOutSearch() throws IOException {
    respond("{\"timed_out\":true," + COUNTS + "}");

    assertThrows(
        IllegalStateException.class,
        () ->
            ElasticSearchDashboardSearchService.rejectingPartialResults(es)
                .getDataLibraryCounts(user));
  }

  @Test
  void theReplayServiceRejectsAFailedShard() throws IOException {
    respond("{\"timed_out\":false,\"_shards\":{\"total\":2,\"failed\":1}," + COUNTS + "}");

    assertThrows(
        IllegalStateException.class,
        () ->
            ElasticSearchDashboardSearchService.rejectingPartialResults(es)
                .getDataLibraryCounts(user));
  }

  @Test
  void theReplayServiceReadsACompleteSearch() throws IOException {
    respond("{\"timed_out\":false,\"_shards\":{\"total\":2,\"failed\":0}," + COUNTS + "}");

    assertEquals(
        1,
        ElasticSearchDashboardSearchService.rejectingPartialResults(es)
            .getDataLibraryCounts(user)
            .studies());
  }

  /** The dashboards keep their counts of a partial search. */
  @Test
  void theDashboardServiceStillReadsAPartialSearch() throws IOException {
    respond("{\"timed_out\":true," + COUNTS + "}");

    assertEquals(
        1, new ElasticSearchDashboardSearchService(es).getDataLibraryCounts(user).studies());
  }
}
