package org.broadinstitute.consent.http.service.search.parity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.models.DashboardSummary.DataLibrary;
import org.broadinstitute.consent.http.service.DashboardSearchService.DacSearchCounts;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.Counts;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.FacetBucket;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.Rows;
import org.junit.jupiter.api.Test;

class TypedSideTest {

  @Test
  void readsRows() {
    Rows rows =
        new Rows(
            "datasets",
            2,
            new TypedSearchRequest.Page(0, 25),
            List.of(Map.of("datasetId", 7), Map.of("datasetId", 9)),
            Map.of("dac", List.of(new FacetBucket("Broad DAC", 2))));
    SideResult r = TypedSide.read(rows);
    assertEquals(List.of("7", "9"), r.ids());
    assertEquals(2L, r.total());
    assertEquals(Map.of("dac", Map.of("Broad DAC", 2L)), r.facets());
    assertFalse(r.refused());
  }

  @Test
  void readsStudyRowsByStudyId() {
    Rows rows =
        new Rows(
            "studies",
            1,
            new TypedSearchRequest.Page(0, 25),
            List.of(Map.of("studyId", 4)),
            Map.of());
    assertEquals(List.of("4"), TypedSide.read(rows).ids());
  }

  @Test
  void rowWithoutIdThrows() {
    Rows rows =
        new Rows(
            "datasets",
            1,
            new TypedSearchRequest.Page(0, 25),
            List.of(Map.of("datasetName", "x")),
            Map.of());
    assertThrows(IllegalStateException.class, () -> TypedSide.read(rows));
  }

  @Test
  void readsCounts() {
    SideResult r = TypedSide.read(new Counts("counts", Map.of("datasets", 3L)));
    assertEquals(Map.of("datasets", 3L), r.counts());
    assertFalse(r.isEmpty());
  }

  @Test
  void readsDashboardRecord() {
    SideResult r = TypedSide.readDashboard(new DacSearchCounts(new DataLibrary(1, 2, 3, 4), 5));
    assertEquals(
        Map.of(
            "dataLibrary.studies", 1L,
            "dataLibrary.datasets", 2L,
            "dataLibrary.models", 3L,
            "dataLibrary.workspaces", 4L,
            "dacDatasets", 5L),
        r.counts());
  }

  @Test
  void refusedSideIsFlaggedAndEmptyIsDetected() {
    assertTrue(SideResult.ofRefused().refused());
    assertTrue(TypedSide.read(new Counts("counts", Map.of("datasets", 0L))).isEmpty());
  }
}
