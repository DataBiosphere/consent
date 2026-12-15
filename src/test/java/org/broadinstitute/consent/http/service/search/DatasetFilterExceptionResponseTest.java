package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;

import jakarta.ws.rs.core.Response;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.resources.Resource;
import org.junit.jupiter.api.Test;

class DatasetFilterExceptionResponseTest {

  private static final class TestResource extends Resource {
    Response respond(Exception e) {
      return createExceptionResponse(e);
    }
  }

  @Test
  void testBadFilterGetsABadRequestThatNamesOnlyTheKey() {
    DatasetFilterException empty = DatasetFilterException.emptyValues(DatasetSearchKey.DAC);

    Response response = new TestResource().respond(empty);

    assertEquals(400, response.getStatus());
    assertEquals("Empty filter values: dac", ((Error) response.getEntity()).message());
  }
}
