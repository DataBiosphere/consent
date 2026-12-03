package org.broadinstitute.consent.http.service;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.exactly;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.tomakehurst.wiremock.http.Fault;
import com.google.api.client.http.HttpStatusCodes;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.HttpHeaders;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URL;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import org.broadinstitute.consent.http.WireMockTestHelper;
import org.broadinstitute.consent.http.configurations.ServicesConfiguration;
import org.broadinstitute.consent.http.enumeration.SupportRequestType;
import org.broadinstitute.consent.http.exceptions.UnprocessableEntityException;
import org.broadinstitute.consent.http.models.support.DuosTicket;
import org.broadinstitute.consent.http.models.support.SupportRequester;
import org.broadinstitute.consent.http.models.support.TicketFactory;
import org.broadinstitute.consent.http.models.support.TicketFields;
import org.broadinstitute.consent.http.util.HttpClientUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
class SupportRequestServiceTest extends WireMockTestHelper {

  private SupportRequestService service;
  @Mock private ServicesConfiguration config;

  @BeforeEach
  void init() {
    service = new SupportRequestService(new HttpClientUtil(config), new TicketFactory(), config);
  }

  @Test
  void testPostTicketToSupport() throws Exception {
    DuosTicket ticket = generateTicket();
    String expectedBody = ticket.toString();

    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportRequestUrl()).thenReturn(mockServerBaseUrl() + "/");
    wireMockServer.stubFor(
        post(anyUrl())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withStatus(HttpStatusCodes.STATUS_CODE_CREATED)
                    .withBody(expectedBody)));

    service.postTicketToSupport(ticket);
    URL supportUrl = URI.create(config.postSupportRequestUrl()).toURL();
    wireMockServer.verify(
        exactly(1),
        postRequestedFor(urlPathEqualTo(supportUrl.getPath()))
            .withRequestBody(equalTo(expectedBody)));
  }

  @Test
  void testSubmitTicketSendsTheTicketWithTheRequesterNote() throws Exception {
    TicketFields fields =
        new TicketFields(
            "Ada",
            SupportRequestType.QUESTION,
            "ada@example.org",
            "Help",
            "Hi",
            "https://example.com",
            List.of());
    String expectedBody =
        TicketFactory.createTicket(fields, SupportRequester.unverified()).toString();
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportRequestUrl()).thenReturn(mockServerBaseUrl() + "/");
    wireMockServer.stubFor(
        post(anyUrl())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withStatus(HttpStatusCodes.STATUS_CODE_CREATED)
                    .withBody(expectedBody)));

    service.submitTicket(fields, SupportRequester.unverified());

    // Checked directly too, since the expected body comes from the same factory.
    wireMockServer.verify(
        exactly(1),
        postRequestedFor(anyUrl())
            .withRequestBody(equalTo(expectedBody))
            .withRequestBody(containing("Requester: not signed in.")));
  }

  @Test
  void testPostTicketToSupportNotificationsNotActivated() {
    DuosTicket ticket = generateTicket();
    when(config.isActivateSupportNotifications()).thenReturn(false);
    // verify no requests sent if activateSupportNotifications is false; throw error if post
    // attempted
    wireMockServer.stubFor(
        any(anyUrl()).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    assertThrows(BadRequestException.class, () -> service.postTicketToSupport(ticket));
  }

  @Test
  void testPostTicketToSupportNotificationsUnprocessableEntity() {
    DuosTicket ticket = generateTicket();
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportRequestUrl()).thenReturn(mockServerBaseUrl() + "/");
    wireMockServer.stubFor(
        any(anyUrl())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withStatus(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY)));
    assertThrows(UnprocessableEntityException.class, () -> service.postTicketToSupport(ticket));
  }

  @Test
  void testPostTicketToSupportServerError() {
    DuosTicket ticket = generateTicket();
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportRequestUrl()).thenReturn(mockServerBaseUrl() + "/");
    wireMockServer.stubFor(
        any(anyUrl())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withStatus(HttpStatusCodes.STATUS_CODE_SERVER_ERROR)));
    assertThrows(ServerErrorException.class, () -> service.postTicketToSupport(ticket));
  }

  @Test
  void testPostAttachmentToSupport() throws Exception {
    String expectedBody =
        """
        { "upload": { "token": "token string" } }
        """;
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportUploadUrl()).thenReturn(mockServerBaseUrl() + "/");
    wireMockServer.stubFor(
        post(anyUrl())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withStatus(HttpStatusCodes.STATUS_CODE_CREATED)
                    .withBody(expectedBody)));
    service = new SupportRequestService(new HttpClientUtil(config), new TicketFactory(), config);
    service.postAttachmentToSupport("Test".getBytes());
    URL supportUrl = URI.create(config.postSupportUploadUrl()).toURL();
    wireMockServer.verify(exactly(1), postRequestedFor(urlPathEqualTo(supportUrl.getPath())));
  }

  @Test
  void testPostTicketToSupportUnableToParseResponse() {
    // This case should never happen, but we do inspect the response for a valid "upload" object.
    // We need to ensure that the service handles invalid response formats correctly.
    String expectedBody =
        """
        { "invalid": { "missing_token": "token string" } }
        """;
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportUploadUrl()).thenReturn(mockServerBaseUrl() + "/");
    wireMockServer.stubFor(
        post(anyUrl())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withStatus(HttpStatusCodes.STATUS_CODE_CREATED)
                    .withBody(expectedBody)));
    assertThrows(
        ServerErrorException.class, () -> service.postAttachmentToSupport("Test".getBytes()));
  }

  @Test
  void testPostAttachmentToSupportNotificationsNotActivated() {
    when(config.isActivateSupportNotifications()).thenReturn(false);
    // verify no requests sent if activateSupportNotifications is false; throw error if post
    // attempted
    wireMockServer.stubFor(
        any(anyUrl()).willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER)));
    assertThrows(
        BadRequestException.class, () -> service.postAttachmentToSupport("Test".getBytes()));
  }

  @Test
  void testPostAttachmentToSupportServerError() {
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportUploadUrl()).thenReturn(mockServerBaseUrl() + "/");
    wireMockServer.stubFor(
        any(anyUrl())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withStatus(HttpStatusCodes.STATUS_CODE_SERVER_ERROR)));
    assertThrows(
        ServerErrorException.class, () -> service.postAttachmentToSupport("Test".getBytes()));
  }

  @Test
  void testPostAttachmentToSupportUnprocessableEntity() {
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportUploadUrl()).thenReturn(mockServerBaseUrl() + "/");
    wireMockServer.stubFor(
        any(anyUrl())
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withStatus(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY)));
    assertThrows(
        UnprocessableEntityException.class,
        () -> service.postAttachmentToSupport("Test".getBytes()));
  }

  // A Zendesk that takes the connection and stops reading can't hold an attachment's call, and
  // with it the upload's memory and its place under the upload cap: at the deadline the call is
  // cancelled, its connection closed, and it fails. The socket here is never read, so once its
  // buffers fill the write blocks; a write timeout on NetHttpTransport left such a call blocked.
  @Test
  void testAnAttachmentToAZendeskThatStopsReadingEndsAtTheDeadline() throws Exception {
    try (ServerSocket stalled = new ServerSocket(0)) {
      when(config.isActivateSupportNotifications()).thenReturn(true);
      when(config.postSupportUploadUrl())
          .thenReturn("http://localhost:" + stalled.getLocalPort() + "/");
      SupportRequestService deadlined =
          new SupportRequestService(
              new HttpClientUtil(config), new TicketFactory(), config, Duration.ofMillis(500));
      byte[] attachment = new byte[25_000_000];

      ServerErrorException e =
          assertTimeoutPreemptively(
              Duration.ofSeconds(30),
              () ->
                  assertThrows(
                      ServerErrorException.class,
                      () -> deadlined.postAttachmentToSupport(attachment)));

      assertEquals(500, e.getResponse().getStatus());
    }
  }

  // Zendesk's 503 with a Retry-After is not retried after it: the call ends at once, and within the
  // deadline. The client's default retry would sleep past the deadline, where its cancel can't
  // reach.
  @Test
  void testAnAttachmentIsNotRetriedAfterZendesksRetryAfter() throws Exception {
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportUploadUrl()).thenReturn(mockServerBaseUrl() + "/");
    wireMockServer.stubFor(
        post(anyUrl())
            .willReturn(
                aResponse()
                    .withStatus(HttpStatusCodes.STATUS_CODE_SERVICE_UNAVAILABLE)
                    .withHeader("Retry-After", "5")));
    SupportRequestService deadlined =
        new SupportRequestService(
            new HttpClientUtil(config), new TicketFactory(), config, Duration.ofSeconds(1));

    long start = System.nanoTime();
    assertThrows(
        ServerErrorException.class, () -> deadlined.postAttachmentToSupport("Test".getBytes()));

    assertTrue(Duration.ofNanos(System.nanoTime() - start).compareTo(Duration.ofSeconds(4)) < 0);
    wireMockServer.verify(exactly(1), postRequestedFor(anyUrl()));
  }

  // Zendesk limiting Consent's calls is a 503 for the client, with Zendesk's Retry-After. A
  // ServerErrorException can't carry a 4xx, so this used to fail with an IllegalArgumentException.
  @Test
  void testPostAttachmentToSupportTooManyRequests() {
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportUploadUrl()).thenReturn(mockServerBaseUrl() + "/");
    stubZendeskStatus(429, "30");
    SupportRequestService logging = spy(service);

    ServiceUnavailableException e =
        assertThrows(
            ServiceUnavailableException.class,
            () -> logging.postAttachmentToSupport("Test".getBytes()));
    // Resource doesn't log a 503, so it is logged and sent to Sentry here, once.
    verify(logging).logException("Error sending attachment to support: 429", e);

    assertEquals(503, e.getResponse().getStatus());
    assertEquals("30", e.getResponse().getHeaderString(HttpHeaders.RETRY_AFTER));
    assertEquals(SupportRequestService.SUPPORT_BUSY_MESSAGE, e.getMessage());
  }

  @Test
  void testPostTicketToSupportTooManyRequests() {
    DuosTicket ticket = generateTicket();
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportRequestUrl()).thenReturn(mockServerBaseUrl() + "/");
    stubZendeskStatus(429, null);

    ServiceUnavailableException e =
        assertThrows(ServiceUnavailableException.class, () -> service.postTicketToSupport(ticket));

    assertNull(e.getResponse().getHeaderString(HttpHeaders.RETRY_AFTER));
  }

  // Any other status Zendesk returns, a 4xx included, is a server error: Consent's call failed,
  // not the client's request. A 401 or 404 must not tell the browser it is unauthorized or lost.
  @ParameterizedTest
  @ValueSource(ints = {400, 401, 403, 404, 409, 413})
  void testPostAttachmentToSupportOtherClientError(int status) {
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportUploadUrl()).thenReturn(mockServerBaseUrl() + "/");
    stubZendeskStatus(status, null);

    ServerErrorException e =
        assertThrows(
            ServerErrorException.class, () -> service.postAttachmentToSupport("Test".getBytes()));

    assertEquals(500, e.getResponse().getStatus());
    assertTrue(e.getMessage().contains(Integer.toString(status)), e.getMessage());
  }

  @Test
  void testPostTicketToSupportOtherClientError() {
    DuosTicket ticket = generateTicket();
    when(config.isActivateSupportNotifications()).thenReturn(true);
    when(config.postSupportRequestUrl()).thenReturn(mockServerBaseUrl() + "/");
    stubZendeskStatus(401, null);
    SupportRequestService logging = spy(service);

    ServerErrorException e =
        assertThrows(ServerErrorException.class, () -> logging.postTicketToSupport(ticket));

    assertEquals(500, e.getResponse().getStatus());
    // Resource logs it and sends it to Sentry; logging it here too would send it twice.
    verify(logging, never()).logException(anyString(), any());
  }

  // Only a number of seconds is passed on; a date, or anything else, is dropped.
  @Test
  void testRetryAfterSeconds() {
    assertEquals(30L, SupportRequestService.retryAfterSeconds("30"));
    assertEquals(0L, SupportRequestService.retryAfterSeconds(" 0 "));
    assertNull(SupportRequestService.retryAfterSeconds(null));
    assertNull(SupportRequestService.retryAfterSeconds("Wed, 21 Oct 2026 07:28:00 GMT"));
    assertNull(SupportRequestService.retryAfterSeconds("-1"));
    assertNull(SupportRequestService.retryAfterSeconds("9999999999"));
  }

  private void stubZendeskStatus(int status, String retryAfter) {
    var response = aResponse().withHeader("Content-Type", "application/json").withStatus(status);
    if (retryAfter != null) {
      response = response.withHeader(HttpHeaders.RETRY_AFTER, retryAfter);
    }
    wireMockServer.stubFor(any(anyUrl()).willReturn(response));
  }

  // Creates support ticket with random values
  private DuosTicket generateTicket() {
    List<SupportRequestType> types = new ArrayList<>(EnumSet.allOf(SupportRequestType.class));
    Collections.shuffle(types);
    return TicketFactory.createTicket(
        new TicketFields(
            randomAlphabetic(10),
            types.get(0),
            randomAlphabetic(10),
            randomAlphabetic(10),
            randomAlphabetic(10),
            randomAlphabetic(10),
            List.of(randomAlphanumeric(10))),
        SupportRequester.unverified());
  }
}
