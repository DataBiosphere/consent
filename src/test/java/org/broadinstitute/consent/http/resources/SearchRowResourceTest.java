package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.AbstractTestHelper;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.SearchRowCheck;
import org.broadinstitute.consent.http.service.SearchRowService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SearchRowResourceTest extends AbstractTestHelper {

  @Mock private SearchRowService service;
  @Mock private DuosUser duosUser;

  private SearchRowResource resource;

  @BeforeEach
  void setUp() {
    resource = new SearchRowResource(service);
  }

  @Test
  void everyEndpointIsAdminOnly() {
    EndpointRoles.assertEveryEndpointAdmits(SearchRowResource.class, Set.of(Resource.ADMIN));
  }

  @Test
  void theCheckReturnsTheServiceResult() {
    SearchRowCheck check = new SearchRowCheck(List.of(1), List.of(2));
    when(service.check()).thenReturn(check);

    try (var response = resource.check(duosUser)) {
      assertEquals(200, response.getStatus());
      assertEquals(check, response.getEntity());
    }
  }

  @Test
  void aFailedCheckIsAServerError() {
    when(service.check()).thenThrow(new IllegalStateException("database down"));

    try (var response = resource.check(duosUser)) {
      assertEquals(500, response.getStatus());
    }
  }
}
