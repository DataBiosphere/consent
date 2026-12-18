package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.AbstractTestHelper;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.SearchRowCheck;
import org.broadinstitute.consent.http.models.SearchRowRebuild;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.SearchRowService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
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
    SearchRowCheck check = new SearchRowCheck(List.of(1), List.of(2), List.of(3));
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

  @Test
  void aRebuildPassesItsPageToTheService() {
    User user = new User();
    when(duosUser.getUser()).thenReturn(user);
    SearchRowRebuild page = new SearchRowRebuild(3, List.of(), List.of(), 40);
    when(service.rebuild(user, 20, 3)).thenReturn(page);

    try (var response = resource.rebuild(duosUser, "20", "3")) {
      assertEquals(200, response.getStatus());
      assertEquals(
          "{\"rebuilt\":3,\"skipped\":[],\"failed\":[],\"nextAfterDatasetId\":40}",
          response.getEntity());
    }
  }

  @Test
  void theLastPageWritesANullCursor() {
    User user = new User();
    when(duosUser.getUser()).thenReturn(user);
    when(service.rebuild(user, 0, SearchRowResource.DEFAULT_REBUILD_LIMIT))
        .thenReturn(new SearchRowRebuild(1, List.of(), List.of(), null));

    try (var response = resource.rebuild(duosUser, null, null)) {
      assertEquals(
          "{\"rebuilt\":1,\"skipped\":[],\"failed\":[],\"nextAfterDatasetId\":null}",
          response.getEntity());
    }
  }

  @Test
  void aRebuildPageDefaultsToTheFirstPage() {
    User user = new User();
    when(duosUser.getUser()).thenReturn(user);
    when(service.rebuild(eq(user), eq(0), eq(SearchRowResource.DEFAULT_REBUILD_LIMIT)))
        .thenReturn(new SearchRowRebuild(0, List.of(), List.of(), null));

    try (var response = resource.rebuild(duosUser, null, null)) {
      assertEquals(200, response.getStatus());
    }
  }

  @ParameterizedTest
  @CsvSource({"x, 1", "0, x", "0, 0", "0, 101"})
  void aBadPageIsABadRequest(String afterDatasetId, String limit) {
    try (var response = resource.rebuild(duosUser, afterDatasetId, limit)) {
      assertEquals(400, response.getStatus());
    }
    verifyNoInteractions(service);
  }

  @Test
  void aRebuildWhileTheWritesAreOffIsAConflict() {
    when(service.rebuild(any(), anyInt(), anyInt()))
        .thenThrow(new ConsentConflictException("Search row writes are off"));

    try (var response = resource.rebuild(duosUser, null, null)) {
      assertEquals(409, response.getStatus());
    }
  }
}
