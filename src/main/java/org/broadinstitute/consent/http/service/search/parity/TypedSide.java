package org.broadinstitute.consent.http.service.search.parity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.Counts;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.FacetBucket;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse.Rows;

/** Reads the typed side of a pair into a {@link SideResult}. */
public final class TypedSide {

  private TypedSide() {}

  public static SideResult read(TypedSearchResponse response) {
    return switch (response) {
      case Rows rows -> {
        String idField = "studies".equals(rows.view()) ? "studyId" : "datasetId";
        List<String> ids =
            rows.results().stream()
                .map(
                    r -> {
                      if (r.get(idField) == null) {
                        throw new IllegalStateException("Typed row without id");
                      }
                      return String.valueOf(r.get(idField));
                    })
                .toList();
        Map<String, Map<String, Long>> facets = new LinkedHashMap<>();
        rows.facets()
            .forEach(
                (key, buckets) -> {
                  Map<String, Long> counts = new LinkedHashMap<>();
                  for (FacetBucket b : buckets) {
                    counts.put(b.value(), b.count());
                  }
                  facets.put(key, counts);
                });
        yield new SideResult(ids, rows.total(), facets, Map.of(), false);
      }
      case Counts counts -> new SideResult(List.of(), null, Map.of(), counts.totals(), false);
    };
  }

  public static SideResult readDashboard(Object pgValue) {
    return SideResult.dashboard(pgValue);
  }
}
