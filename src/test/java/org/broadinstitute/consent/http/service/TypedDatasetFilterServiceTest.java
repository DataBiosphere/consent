package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.service.search.DatasetFilters;
import org.junit.jupiter.api.Test;

class TypedDatasetFilterServiceTest extends DAOTestHelper {

  @Test
  void testNoVisibleDatasetMatchesNothing() {
    TypedDatasetFilterService service = new TypedDatasetFilterService(jdbi);

    assertEquals(List.of(), service.findMatchingDatasetIds(List.of(), DatasetFilters.NONE, 0, 10));
    assertEquals(0, service.countMatchingDatasets(List.of(), DatasetFilters.NONE));
  }
}
