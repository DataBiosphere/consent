package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.api.client.http.HttpStatusCodes;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.configurations.StoreConfiguration;
import org.broadinstitute.consent.http.configurations.SupportRateLimitConfiguration;
import org.broadinstitute.consent.http.enumeration.SupportRequestType;
import org.broadinstitute.consent.http.exceptions.UnprocessableEntityException;
import org.broadinstitute.consent.http.filters.PublicRateLimitFilter;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.models.support.SupportRequester;
import org.broadinstitute.consent.http.service.SupportRequestService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

@ExtendWith(MockitoExtension.class)
public class SupportResourceTest extends ResourceTest {

  @Mock private SupportRequestService supportRequestService;

  private SupportResource supportResource;

  private static final String CLIENT = "192.0.2.10";

  @BeforeEach
  public void setUp() {
    StoreConfiguration storeConfiguration = new StoreConfiguration();
    storeConfiguration.setMaxUploadBytes(4);
    supportResource = resource(storeConfiguration, limits(8, 2));
  }

  @ParameterizedTest
  @EnumSource(SupportRequestType.class)
  void testPostRequestSuccess(SupportRequestType type) throws Exception {
    String body =
        """
        {
          "name": "Test User",
          "email": "test.user@example.com",
          "subject": "Test Subject",
          "description": "Test Description",
          "type": "%s",
          "url": "https://example.com",
          "uploads": [
            "token1",
            "token2",
          ]
        }
        """
            .formatted(type);
    when(supportRequestService.submitTicket(any(), any())).thenReturn(new JsonObject());
    try (Response response = supportResource.postRequest(body)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, response.getStatus());
    }
  }

  @Test
  void testAnOpenRequestIsMarkedUnverified() throws Exception {
    String body =
        """
        {"name": "Ada", "email": "ada@example.org", "subject": "Help", "description": "Hi",
         "type": "QUESTION", "url": "https://example.com"}
        """;
    when(supportRequestService.submitTicket(any(), any())).thenReturn(new JsonObject());

    try (Response response = supportResource.postRequest(body)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, response.getStatus());
    }
    ArgumentCaptor<SupportRequester> requester = ArgumentCaptor.forClass(SupportRequester.class);
    verify(supportRequestService).submitTicket(any(), requester.capture());
    assertEquals(SupportRequester.unverified(), requester.getValue());
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(
      strings = {" ", "null", "[]", "123", "{\"uploads\": \"x\"}", "{\"type\": \"BOGUS\"}"})
  void testAnEmptyOrMalformedRequestIsABadRequest(String body) {
    try (Response response = supportResource.postRequest(body)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  private static Stream<Arguments> testPostRequestInvalidFields() {
    return Stream.of(
        Arguments.of(
            """
            {
              "email": "test.user@example.com",
              "subject": "Test Subject",
              "description": "Test Description",
              "type": "QUESTION",
              "url": "https://example.com",
              "uploads": ["token1", "token2"]
            }
            """),
        Arguments.of(
            """
            {
              "name": "Test User",
              "subject": "Test Subject",
              "description": "Test Description",
              "type": "QUESTION",
              "url": "https://example.com",
              "uploads": ["token1", "token2"]
            }
            """),
        Arguments.of(
            """
            {
              "name": "Test User",
              "email": "test.user@example.com",
              "description": "Test Description",
              "type": "QUESTION",
              "url": "https://example.com",
              "uploads": ["token1", "token2"]
            }
            """),
        Arguments.of(
            """
            {
              "name": "Test User",
              "email": "test.user@example.com",
              "subject": "Test Subject",
              "type": "QUESTION",
              "url": "https://example.com",
              "uploads": ["token1", "token2"]
            }
            """),
        Arguments.of(
            """
            {
              "name": "Test User",
              "email": "test.user@example.com",
              "subject": "Test Subject",
              "description": "Test Description",
              "url": "https://example.com",
              "uploads": ["token1", "token2"]
            }
            """),
        Arguments.of(
            """
            {
              "name": "Test User",
              "email": "test.user@example.com",
              "subject": "Test Subject",
              "description": "Test Description",
              "type": "QUESTION",
              "uploads": ["token1", "token2"]
            }
            """));
  }

  @ParameterizedTest
  @MethodSource
  void testPostRequestInvalidFields(String body) {
    try (Response response = supportResource.postRequest(body)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_BAD_REQUEST, response.getStatus());
    }
  }

  @Test
  void testUnprocessableTicket() throws Exception {
    doThrow(new UnprocessableEntityException("Unprocessable"))
        .when(supportRequestService)
        .submitTicket(any(), any());
    try (Response response =
        supportResource.postRequest(
            """
        {
          "name": "Test User",
          "email": "test.user@example.com",
          "subject": "Test Subject",
          "description": "Test Description",
          "type": "QUESTION",
          "url": "https://example.com",
          "uploads": ["token1", "token2"]
        }
        """)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY, response.getStatus());
    }
  }

  @Test
  void testPostUpload() throws Exception {
    JsonObject obj = new JsonObject();
    obj.add("token", new JsonPrimitive("token value"));
    when(supportRequestService.postAttachmentToSupport(any())).thenReturn(obj);
    try (Response response = supportResource.postUpload(body("test"), from(CLIENT), null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, response.getStatus());
    }
    // The whole attachment, at the limit, goes to support.
    verify(supportRequestService).postAttachmentToSupport("test".getBytes());
  }

  // Past the limit the attachment is a 413, read no further than one byte past it, and never sent.
  @Test
  void testPostUploadOverTheLimit() throws Exception {
    InputStream body = body("tests and more");

    try (Response response = supportResource.postUpload(body, from(CLIENT), null)) {
      assertEquals(413, response.getStatus());
    }
    assertEquals(" and more", new String(body.readAllBytes()));
    verify(supportRequestService, never()).postAttachmentToSupport(any());
  }

  private static InputStream body(String content) {
    return new ByteArrayInputStream(content.getBytes());
  }

  @Test
  void testUnprocessableUpload() throws Exception {
    doThrow(new UnprocessableEntityException("Unprocessable"))
        .when(supportRequestService)
        .postAttachmentToSupport(any());
    try (Response response = supportResource.postUpload(body("test"), from(CLIENT), null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY, response.getStatus());
    }
  }

  private static SupportRateLimitConfiguration limits(int maxConcurrentUploads, int perClient) {
    SupportRateLimitConfiguration config = new SupportRateLimitConfiguration();
    config.setMaxConcurrentUploads(maxConcurrentUploads);
    config.setMaxConcurrentUploadsPerClient(perClient);
    return config;
  }

  private SupportResource resource(
      StoreConfiguration storeConfiguration, SupportRateLimitConfiguration limits) {
    return new SupportResource(supportRequestService, storeConfiguration, limits);
  }

  /** A resource taking 4-byte uploads, with the given pod cap and per-client limit. */
  private SupportResource resource(int maxConcurrentUploads, int perClient) {
    StoreConfiguration storeConfiguration = new StoreConfiguration();
    storeConfiguration.setMaxUploadBytes(4);
    return resource(storeConfiguration, limits(maxConcurrentUploads, perClient));
  }

  /** A request PublicRateLimitFilter has keyed to the client, or not keyed when null. */
  private static ContainerRequestContext from(String client) {
    ContainerRequestContext request = mock(ContainerRequestContext.class);
    when(request.getProperty(PublicRateLimitFilter.CLIENT_IP_PROPERTY)).thenReturn(client);
    return request;
  }

  // A client with two uploads in progress is refused a third, with a 429 and before its body is
  // read. Another client is not affected, and the client may upload again once one ends.
  @Test
  void testAClientPastItsUploadLimitIsRefusedWithoutReadingTheBody() throws Exception {
    CountDownLatch holding = new CountDownLatch(2);
    CountDownLatch release = new CountDownLatch(1);
    when(supportRequestService.postAttachmentToSupport(any()))
        .thenAnswer(
            _ -> {
              holding.countDown();
              assertTrue(release.await(10, TimeUnit.SECONDS));
              return new JsonObject();
            })
        .thenAnswer(
            _ -> {
              holding.countDown();
              assertTrue(release.await(10, TimeUnit.SECONDS));
              return new JsonObject();
            })
        .thenReturn(new JsonObject());
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      List<Future<Response>> inProgress =
          List.of(
              executor.submit(() -> supportResource.postUpload(body("test"), from(CLIENT), null)),
              executor.submit(() -> supportResource.postUpload(body("test"), from(CLIENT), null)));
      assertTrue(holding.await(10, TimeUnit.SECONDS));
      ByteArrayInputStream refusedBody = new ByteArrayInputStream("test".getBytes());

      try (Response refused = supportResource.postUpload(refusedBody, from(CLIENT), null)) {
        assertEquals(429, refused.getStatus());
        assertEquals(
            Integer.toString(SupportResource.CLIENT_UPLOADS_RETRY_AFTER_SECONDS),
            refused.getHeaderString(HttpHeaders.RETRY_AFTER));
        assertEquals(new Error(SupportResource.CLIENT_UPLOADS_MESSAGE, 429), refused.getEntity());
      }
      assertEquals(4, refusedBody.available());
      try (Response other = supportResource.postUpload(body("test"), from("192.0.2.11"), null)) {
        assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, other.getStatus());
      }

      release.countDown();
      for (Future<Response> upload : inProgress) {
        try (Response response = upload.get(10, TimeUnit.SECONDS)) {
          assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, response.getStatus());
        }
      }
      try (Response again = supportResource.postUpload(body("test"), from(CLIENT), null)) {
        assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, again.getStatus());
      }
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  // A request without a client key, as only a misconfigured server would have, is still taken.
  @Test
  void testAnUploadWithoutAClientKeyIsNotLimitedByClient() throws Exception {
    when(supportRequestService.postAttachmentToSupport(any())).thenReturn(new JsonObject());
    for (int i = 0; i < 3; i++) {
      try (Response response = supportResource.postUpload(body("test"), from(null), null)) {
        assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, response.getStatus());
      }
    }
  }

  // At the pod's cap, an upload is refused with a 503 before a byte of its body is read, and the
  // upload holding the place is not disturbed. The refused upload is from another client, so only
  // the pod's cap refuses it.
  @Test
  void testAnUploadPastTheCapIsRefusedWithoutReadingItsBody() throws Exception {
    SupportResource capped = resource(1, 2);
    CountDownLatch holding = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    when(supportRequestService.postAttachmentToSupport(any()))
        .thenAnswer(
            _ -> {
              holding.countDown();
              assertTrue(release.await(10, TimeUnit.SECONDS));
              return new JsonObject();
            });
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<Response> first =
          executor.submit(() -> capped.postUpload(body("test"), from(CLIENT), null));
      assertTrue(holding.await(10, TimeUnit.SECONDS));
      ByteArrayInputStream refusedBody = new ByteArrayInputStream("test".getBytes());

      try (Response refused = capped.postUpload(refusedBody, from("192.0.2.11"), null)) {
        assertEquals(503, refused.getStatus());
        assertEquals(
            Integer.toString(SupportResource.UPLOAD_RETRY_AFTER_SECONDS),
            refused.getHeaderString(HttpHeaders.RETRY_AFTER));
        assertEquals(new Error(SupportResource.UPLOADS_BUSY_MESSAGE, 503), refused.getEntity());
      }
      assertEquals(4, refusedBody.available());

      release.countDown();
      try (Response response = first.get(10, TimeUnit.SECONDS)) {
        assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, response.getStatus());
      }
      verify(supportRequestService, times(1)).postAttachmentToSupport(any());
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  // An upload the pod's cap refuses gives back its client's place: with one upload per client, the
  // client refused at the cap can upload as soon as the pod has room.
  @Test
  void testAnUploadRefusedAtTheCapGivesBackItsClientsPlace() throws Exception {
    SupportResource capped = resource(1, 1);
    CountDownLatch holding = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    when(supportRequestService.postAttachmentToSupport(any()))
        .thenAnswer(
            _ -> {
              holding.countDown();
              assertTrue(release.await(10, TimeUnit.SECONDS));
              return new JsonObject();
            })
        .thenReturn(new JsonObject());
    ExecutorService executor = Executors.newSingleThreadExecutor();
    try {
      Future<Response> first =
          executor.submit(() -> capped.postUpload(body("test"), from(CLIENT), null));
      assertTrue(holding.await(10, TimeUnit.SECONDS));
      try (Response refused = capped.postUpload(body("test"), from("192.0.2.11"), null)) {
        assertEquals(503, refused.getStatus());
      }

      release.countDown();
      try (Response response = first.get(10, TimeUnit.SECONDS)) {
        assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, response.getStatus());
      }
      try (Response again = capped.postUpload(body("test"), from("192.0.2.11"), null)) {
        assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, again.getStatus());
      }
    } finally {
      release.countDown();
      executor.shutdownNow();
    }
  }

  // An upload gives its places back however it ends: sent, refused by Zendesk, or over the size
  // limit. With a cap of one and one upload per client, each upload after these would be refused
  // if one had kept a place.
  @Test
  void testAnUploadGivesItsPlaceBackHoweverItEnds() throws Exception {
    SupportResource capped = resource(1, 1);
    when(supportRequestService.postAttachmentToSupport(any()))
        .thenReturn(new JsonObject())
        .thenThrow(new UnprocessableEntityException("Unprocessable"))
        .thenReturn(new JsonObject());

    try (Response sent = capped.postUpload(body("test"), from(CLIENT), null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, sent.getStatus());
    }
    try (Response failed = capped.postUpload(body("test"), from(CLIENT), null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY, failed.getStatus());
    }
    try (Response tooLarge = capped.postUpload(body("tests and more"), from(CLIENT), null)) {
      assertEquals(413, tooLarge.getStatus());
    }
    try (Response sentAgain = capped.postUpload(body("test"), from(CLIENT), null)) {
      assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, sentAgain.getStatus());
    }
  }

  @Test
  void testTheUploadCapDefaultsToEight() {
    assertEquals(8, new SupportRateLimitConfiguration().getMaxConcurrentUploads());
  }

  // Zendesk limiting Consent's calls reaches the client as a 503 with Retry-After.
  @Test
  void testUploadWhileSupportIsBusy() throws Exception {
    doThrow(new ServiceUnavailableException("The support service is busy.", 30L))
        .when(supportRequestService)
        .postAttachmentToSupport(any());
    try (Response response = supportResource.postUpload(body("test"), from(CLIENT), null)) {
      assertEquals(503, response.getStatus());
      assertEquals("30", response.getHeaderString(HttpHeaders.RETRY_AFTER));
      assertEquals(new Error("The support service is busy.", 503), response.getEntity());
    }
  }
}
