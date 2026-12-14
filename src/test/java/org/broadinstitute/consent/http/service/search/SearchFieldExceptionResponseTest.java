package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;

import jakarta.ws.rs.core.Response;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.resources.Resource;
import org.junit.jupiter.api.Test;

class SearchFieldExceptionResponseTest {

  private static final class TestResource extends Resource {
    Response respond(Exception e) {
      return createExceptionResponse(e);
    }
  }

  /** A resource answers a denied key with a 400 and the message of the rule, not with a 500. */
  @Test
  void testDeniedKeyGetsABadRequest() {
    SearchFieldException denied = SearchFieldException.unknownKey(SearchOperation.SORT, "dataUse");

    Response response = new TestResource().respond(denied);

    assertEquals(400, response.getStatus());
    assertEquals("Unknown sort key: dataUse", ((Error) response.getEntity()).message());
  }
}
