package org.broadinstitute.consent.http.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.UserRole;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TypedSearchServiceTest {

  private static final byte[] BODY =
      bytes("{\"view\":\"datasets\",\"scope\":{\"datasetIds\":[101]}}");

  private User user;
  private TypedSearchAuthorizationService authorizationService;
  private TypedSearchService service;

  @BeforeEach
  void setUp() {
    user = new User();
    user.setUserId(3);
    user.setEmail("submitter@example.com");
    UserRoles role = UserRoles.DATASUBMITTER;
    user.setRoles(List.of(new UserRole(null, 3, role.getRoleId(), role.getRoleName(), null)));
    authorizationService = mock(TypedSearchAuthorizationService.class);
    service = new TypedSearchService(new TypedSearchConfiguration(), authorizationService);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"view\":\"datasets\",\"scope\":{\"library\":null}}",
        "{\"view\":\"studies\",\"scope\":{\"ownedByMe\":true}}",
        "{\"view\":\"assets\",\"assetType\":\"models\",\"scope\":{\"library\":\"broad\"}}",
        "{\"view\":\"counts\",\"scope\":{\"ownedByMe\":true}}"
      })
  void eachViewFailsClosedUntilItHasAReader(String body) {
    authorizeEachRequest();
    TypedSearchException e = assertThrows(TypedSearchException.class, () -> search(body));

    assertEquals(501, e.status());
    assertEquals("View not available: " + body.substring(9, body.indexOf('"', 9)), e.getMessage());
  }

  @Test
  void theRequestIsCheckedBeforeDispatch() {
    TypedSearchService checked = spy(service);

    TypedSearchException e =
        assertThrows(
            TypedSearchException.class,
            () ->
                checked.search(user, bytes("{\"view\":\"datasets\",\"scope\":{\"dacIds\":[1]}}")));

    assertEquals(403, e.status());
    verify(checked, never()).dispatch(any());
  }

  @Test
  void aRefusedTargetStopsTheRequestBeforeDispatch() {
    TypedSearchService checked = spy(service);
    when(authorizationService.authorize(any(), any()))
        .thenThrow(TypedSearchException.notFound("datasetIds"));

    TypedSearchException e =
        assertThrows(TypedSearchException.class, () -> checked.search(user, BODY));

    assertEquals(404, e.status());
    assertEquals("Not found: datasetIds", e.getMessage());
    verify(checked, never()).dispatch(any());
  }

  @Test
  void aFailureOfTheTargetCheckIsAServerErrorWithAFixedMessage() {
    when(authorizationService.authorize(any(), any()))
        .thenThrow(new IllegalStateException("SELECT 'secret'"));

    TypedSearchException e =
        assertThrows(TypedSearchException.class, () -> service.search(user, BODY));

    assertEquals(500, e.status());
    assertEquals("Search failed", e.getMessage());
  }

  @Test
  void theResponseOfAReaderIsReturned() {
    authorizeEachRequest();
    TypedSearchService reading = spy(service);
    TypedSearchResponse response = new TypedSearchResponse.Counts("counts", Map.of());
    doReturn(response).when(reading).dispatch(any(AuthorizedSearch.class));

    assertSame(
        response,
        reading.search(user, bytes("{\"view\":\"counts\",\"scope\":{\"library\":null}}")));
  }

  @Test
  void aFailureOfAReaderIsAServerErrorWithAFixedMessage() {
    authorizeEachRequest();
    TypedSearchService failing = spy(service);
    doThrow(new IllegalStateException("SELECT 'secret'"))
        .when(failing)
        .dispatch(any(AuthorizedSearch.class));

    TypedSearchException e =
        assertThrows(
            TypedSearchException.class,
            () ->
                failing.search(
                    user, bytes("{\"view\":\"datasets\",\"scope\":{\"library\":null}}")));

    assertEquals(500, e.status());
    assertEquals("Search failed", e.getMessage());
  }

  @Test
  void theBodyLimitComesFromTheConfiguration() {
    TypedSearchConfiguration configuration = new TypedSearchConfiguration();
    configuration.setMaxBodyBytes(2048);

    assertEquals(1_048_576, service.maxBodyBytes());
    assertEquals(2048, new TypedSearchService(configuration, authorizationService).maxBodyBytes());
  }

  private void authorizeEachRequest() {
    when(authorizationService.authorize(any(), any()))
        .thenAnswer(
            invocation ->
                new AuthorizedSearch(
                    invocation.getArgument(0), invocation.getArgument(1), Set.of()));
  }

  private void search(String body) {
    service.search(user, bytes(body));
  }

  private static byte[] bytes(String body) {
    return body.getBytes(StandardCharsets.UTF_8);
  }
}
