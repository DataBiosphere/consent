package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.annotation.security.PermitAll;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.broadinstitute.consent.http.configurations.TypedSearchConfiguration;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.UserRole;
import org.broadinstitute.consent.http.service.TypedDatasetService;
import org.broadinstitute.consent.http.service.TypedSearchAuthorizationService;
import org.broadinstitute.consent.http.service.TypedSearchQueries;
import org.broadinstitute.consent.http.service.TypedSearchQueries.QueryBudget;
import org.broadinstitute.consent.http.service.TypedSearchService;
import org.broadinstitute.consent.http.service.search.AuthorizedSearch;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.service.search.TypedSearchRequest;
import org.broadinstitute.consent.http.service.search.TypedSearchResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class TypedSearchResourceTest {

  @Mock private DuosUser duosUser;
  @Mock private TypedSearchAuthorizationService authorizationService;
  @Mock private TypedDatasetService typedDatasetService;
  @Mock private TypedSearchQueries queries;

  private User user;
  private TypedSearchResource resource;

  @BeforeEach
  void setUp() {
    user = new User();
    user.setUserId(7);
    user.setEmail("researcher@example.com");
    resource =
        new TypedSearchResource(
            new TypedSearchService(
                authorizationService,
                typedDatasetService,
                queries,
                new TypedSearchConfiguration()));
  }

  @Test
  void eachSignedInUserCanCallTheEndpoint() throws NoSuchMethodException {
    assertNotNull(
        TypedSearchResource.class
            .getMethod("search", DuosUser.class, String.class, InputStream.class)
            .getAnnotation(PermitAll.class));
  }

  @Test
  void aValidRequestFailsClosedWhileTheViewHasNoReader() {
    signedIn(UserRoles.RESEARCHER);
    authorizeEachRequest();

    try (Response response = post("{\"view\":\"studies\",\"scope\":{\"library\":null}}")) {
      assertError(response, 501, "View not available: studies");
    }
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "{\"view\":\"datasets\"} | 400 | Missing field: scope",
        "not json | 400 | Request body must be one JSON object",
        "{\"view\":\"counts\",\"scope\":{\"library\":null},\"page\":{}} | 400"
            + " | Field not accepted by view counts: page",
        "{\"view\":\"datasets\",\"scope\":{\"ownedByMe\":true},\"x\":1} | 403"
            + " | Not permitted: ownedByMe",
      })
  void aRefusedRequestGetsTheStatusAndMessageOfTheContract(
      String body, int status, String message) {
    signedIn(UserRoles.RESEARCHER);

    try (Response response = post(body)) {
      assertError(response, status, message);
    }
  }

  @Test
  void aTargetThatTheUserCannotSeeIsNotFound() {
    signedIn(UserRoles.RESEARCHER);
    runQueries();
    when(authorizationService.authorize(any(), any(), any()))
        .thenThrow(TypedSearchException.notFound("datasetIds"));

    try (Response response = post("{\"view\":\"datasets\",\"scope\":{\"datasetIds\":[101]}}")) {
      assertError(response, 404, "Not found: datasetIds");
    }
  }

  @Test
  void aMessageNeverRepeatsTheSearchText() {
    signedIn(UserRoles.RESEARCHER);
    String search = "secret-" + "s".repeat(1_000);

    try (Response response =
        post(
            "{\"view\":\"datasets\",\"scope\":{\"library\":null},\"search\":\"%s\"}"
                .formatted(search))) {
      assertError(response, 400, "Field search is longer than 1000 characters");
    }
  }

  @Test
  void aDeclaredLengthPastTheLimitIsRefusedBeforeTheBodyIsRead() {
    InputStream body = mock(InputStream.class);

    try (Response response = resource.search(duosUser, "1048577", body)) {
      assertError(response, 413, "Request body is larger than 1048576 bytes");
    }
    verifyNoInteractions(body, duosUser);
  }

  @Test
  void aBodyPastTheLimitIsRefusedWithoutALength() {
    TypedSearchConfiguration configuration = new TypedSearchConfiguration();
    configuration.setMaxBodyBytes(10);
    TypedSearchResource small =
        new TypedSearchResource(
            new TypedSearchService(
                authorizationService, typedDatasetService, queries, configuration));

    try (Response response = small.search(duosUser, null, stream("{\"view\":\"datasets\"}"))) {
      assertError(response, 413, "Request body is larger than 10 bytes");
    }
    verifyNoInteractions(duosUser);
  }

  @Test
  void aBodyThatCannotBeReadIsABadRequest() throws IOException {
    InputStream body = mock(InputStream.class);
    when(body.readNBytes(anyInt())).thenThrow(new IOException("connection reset"));

    try (Response response = resource.search(duosUser, null, body)) {
      assertError(response, 400, "Request body could not be read");
    }
  }

  @Test
  void aFailureOfTheServiceIsAServerErrorWithAFixedMessage() {
    TypedSearchService service = mock(TypedSearchService.class);
    when(service.maxBodyBytes()).thenReturn(100);
    when(duosUser.getUser()).thenReturn(user);
    when(service.search(any(User.class), any()))
        .thenThrow(new IllegalStateException("SELECT 'secret'"));

    try (Response response =
        new TypedSearchResource(service).search(duosUser, null, stream("{}"))) {
      assertError(response, 500, "Search failed");
    }
  }

  @Test
  void aResponseIsWrittenAsJsonWithoutNulls() {
    TypedSearchService service = mock(TypedSearchService.class);
    when(service.maxBodyBytes()).thenReturn(100);
    when(duosUser.getUser()).thenReturn(user);
    when(service.search(any(User.class), any()))
        .thenReturn(
            new TypedSearchResponse.Rows(
                "datasets", 0, new TypedSearchRequest.Page(0, 25), List.of(), null));

    try (Response response =
        new TypedSearchResource(service).search(duosUser, null, stream("{}"))) {
      assertEquals(200, response.getStatus());
      assertEquals(
          "{\"view\":\"datasets\",\"total\":0,\"page\":{\"offset\":0,\"limit\":25},"
              + "\"results\":[]}",
          response.getEntity());
    }
  }

  @Test
  void aBodyOfExactlyTheLimitIsRead() {
    signedIn(UserRoles.RESEARCHER);
    authorizeEachRequest();
    String body = "{\"view\":\"studies\",\"scope\":{\"library\":null}}";
    TypedSearchConfiguration configuration = new TypedSearchConfiguration();
    configuration.setMaxBodyBytes(body.getBytes(StandardCharsets.UTF_8).length);
    TypedSearchResource exact =
        new TypedSearchResource(
            new TypedSearchService(
                authorizationService, typedDatasetService, queries, configuration));

    try (Response response =
        exact.search(
            duosUser, String.valueOf(configuration.limits().maxBodyBytes()), stream(body))) {
      assertError(response, 501, "View not available: studies");
    }
  }

  @Test
  void theLargestLimitStillReadsTheBody() {
    TypedSearchService service = mock(TypedSearchService.class);
    when(service.maxBodyBytes()).thenReturn(Integer.MAX_VALUE);
    when(duosUser.getUser()).thenReturn(user);
    when(service.search(any(User.class), any()))
        .thenReturn(
            new TypedSearchResponse.Rows(
                "datasets", 0, new TypedSearchRequest.Page(0, 25), List.of(), null));

    try (Response response =
        new TypedSearchResource(service).search(duosUser, null, stream("{}"))) {
      assertEquals(200, response.getStatus());
    }
    verify(service).search(user, "{}".getBytes(StandardCharsets.UTF_8));
  }

  /** The queries run with a budget that never runs out. */
  private void runQueries() {
    when(queries.run(any()))
        .thenAnswer(
            invocation ->
                invocation.<Function<QueryBudget, ?>>getArgument(0).apply(mock(QueryBudget.class)));
  }

  private void authorizeEachRequest() {
    runQueries();
    when(authorizationService.authorize(any(), any(), any()))
        .thenAnswer(
            invocation ->
                new AuthorizedSearch(
                    invocation.getArgument(0), invocation.getArgument(1), Set.of()));
  }

  private void signedIn(UserRoles role) {
    user.setRoles(List.of(new UserRole(null, 7, role.getRoleId(), role.getRoleName(), null)));
    when(duosUser.getUser()).thenReturn(user);
  }

  private Response post(String body) {
    return resource.search(duosUser, null, stream(body));
  }

  private static InputStream stream(String body) {
    return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
  }

  private static void assertError(Response response, int status, String message) {
    assertEquals(status, response.getStatus());
    assertEquals(new Error(message, status), response.getEntity());
    assertNull(response.getHeaderString("Cache-Control"));
  }
}
