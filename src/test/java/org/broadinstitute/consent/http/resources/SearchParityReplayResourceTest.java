package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.broadinstitute.consent.http.models.AuthUser;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.SearchParityReplayService;
import org.broadinstitute.consent.http.service.search.parity.PairResult;
import org.broadinstitute.consent.http.service.search.parity.PairStatus;
import org.broadinstitute.consent.http.service.search.parity.ReplayReport;
import org.broadinstitute.consent.http.service.search.parity.ReplayRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SearchParityReplayResourceTest {

  @Mock private SearchParityReplayService service;

  private final User user = new User(1, "admin@test.com", "Admin", new Date());
  private final DuosUser duosUser = new DuosUser(new AuthUser("admin@test.com"), user);
  private SearchParityReplayResource resource;

  @BeforeEach
  void setUp() {
    resource = new SearchParityReplayResource(service);
  }

  @Test
  void adminGetsTheReport() {
    ReplayReport report =
        new ReplayReport(
            "abc123",
            Map.of(PairStatus.SAME, 1),
            List.of(
                new PairResult("manage-dac", PairStatus.SAME, null, List.of(), List.of(), null)));
    when(service.replay(any(ReplayRequest.class), eq(false))).thenReturn(report);

    Response response = replay("{\"pairs\":[\"manage-dac\"],\"bindings\":{\"dacIds\":{\"3\":12}}}");

    assertEquals(200, response.getStatus());
    String json = String.valueOf(response.getEntity());
    assertTrue(json.contains("\"catalogVersion\":\"abc123\""), json);
    assertTrue(json.contains("\"same\""), json);
  }

  @Test
  void callsTheServiceWithoutUserBindings() {
    when(service.replay(any(ReplayRequest.class), anyBoolean()))
        .thenReturn(new ReplayReport("v", Map.of(), List.of()));

    replay("{\"pairs\":[\"manage-*\"],\"bindings\":{\"dacIds\":{\"3\":12}}}");

    ArgumentCaptor<ReplayRequest> captor = ArgumentCaptor.forClass(ReplayRequest.class);
    verify(service).replay(captor.capture(), eq(false));
    assertEquals(List.of("manage-*"), captor.getValue().pairs());
    assertEquals(Map.of("3", 12), captor.getValue().bindings().dacIds());
  }

  @Test
  void anEmptyBodyReplaysEveryPair() {
    when(service.replay(any(ReplayRequest.class), eq(false)))
        .thenReturn(new ReplayReport("v", Map.of(), List.of()));

    assertEquals(200, replay("{}").getStatus());
  }

  @Test
  void userBindingsGive400() {
    when(service.replay(any(ReplayRequest.class), eq(false)))
        .thenThrow(new BadRequestException("userIds and emails bindings are not accepted"));

    Response response = replay("{\"bindings\":{\"userIds\":{\"31\":1}}}");

    assertEquals(400, response.getStatus());
  }

  @Test
  void aFilterThatMatchesNoPairGives400() {
    when(service.replay(any(ReplayRequest.class), eq(false)))
        .thenThrow(new BadRequestException("No pair matches the filter"));

    assertEquals(400, replay("{\"pairs\":[\"nope\"]}").getStatus());
  }

  @Test
  void errorMessageHoldsNoBindingValue() {
    String email = "someone.secret@example.org";
    Response response =
        replay(
            "{\"bindings\":{\"emails\":{\"a@x.org\":\"%s\",\"b@x.org\":\"%s\"}}}"
                .formatted(email, email));

    assertEquals(400, response.getStatus());
    String body = String.valueOf(response.getEntity());
    assertFalse(body.contains(email), body);
    assertFalse(body.contains("someone"), body);
    verifyNoInteractions(service);
  }

  @Test
  void aBodyThatIsNotJsonGives400WithoutItsText() {
    Response response = replay("{\"pairs\": \"secret@example.org");

    assertEquals(400, response.getStatus());
    assertFalse(String.valueOf(response.getEntity()).contains("secret"));
    verifyNoInteractions(service);
  }

  @Test
  void aBodyOfNullGives400() {
    Response response = replay("null");

    assertEquals(400, response.getStatus());
    verifyNoInteractions(service);
  }

  @Test
  void contentAfterTheRequestGives400() {
    assertEquals(400, replay("{}{\"pairs\":[\"x\"]}").getStatus());
    verifyNoInteractions(service);
  }

  @Test
  void aFractionalIdGives400() {
    assertEquals(400, replay("{\"bindings\":{\"dacIds\":{\"3\":12.9}}}").getStatus());
    verifyNoInteractions(service);
  }

  @Test
  void aDeclaredLengthOverTheLimitGives413() {
    Response response =
        resource.replay(
            duosUser,
            String.valueOf(SearchParityReplayResource.MAX_BODY_BYTES + 1),
            new ByteArrayInputStream("{}".getBytes(StandardCharsets.UTF_8)));

    assertEquals(413, response.getStatus());
    verify(service, never()).replay(any(), anyBoolean());
  }

  @Test
  void aBodyOverTheLimitGives413() {
    String body = "{\"pairs\":[\"" + "a".repeat(SearchParityReplayResource.MAX_BODY_BYTES) + "\"]}";

    assertEquals(413, replay(body).getStatus());
    verifyNoInteractions(service);
  }

  @Test
  void onlyAnAdminMayReplay() throws NoSuchMethodException {
    EndpointRoles.assertEveryEndpointAdmits(
        SearchParityReplayResource.class, Set.of(Resource.ADMIN));
  }

  private Response replay(String body) {
    return resource.replay(
        duosUser, null, new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
  }
}
