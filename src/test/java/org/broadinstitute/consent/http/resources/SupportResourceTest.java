package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.api.client.http.HttpStatusCodes;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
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

  @BeforeEach
  public void setUp() {
    StoreConfiguration storeConfiguration = new StoreConfiguration();
    storeConfiguration.setMaxUploadBytes(4);
    supportResource = new SupportResource(supportRequestService, storeConfiguration, uploadCap(1));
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
    try (Response response = supportResource.postUpload(body("test"))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, response.getStatus());
    }
    // The whole attachment, at the limit, goes to support.
    verify(supportRequestService).postAttachmentToSupport("test".getBytes());
  }

  // Past the limit the attachment is a 413, read no further than one byte past it, and never sent.
  @Test
  void testPostUploadOverTheLimit() throws Exception {
    InputStream body = body("tests and more");

    try (Response response = supportResource.postUpload(body)) {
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
    try (Response response = supportResource.postUpload(body("test"))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY, response.getStatus());
    }
  }

  private static SupportRateLimitConfiguration uploadCap(int maxConcurrentUploads) {
    SupportRateLimitConfiguration config = new SupportRateLimitConfiguration();
    config.setMaxConcurrentUploads(maxConcurrentUploads);
    return config;
  }

  // At the cap, an upload is refused with a 503 before a byte of its body is read, and the upload
  // holding the place is not disturbed.
  @Test
  void testAnUploadPastTheCapIsRefusedWithoutReadingItsBody() throws Exception {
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
      Future<Response> first = executor.submit(() -> supportResource.postUpload(body("test")));
      assertTrue(holding.await(10, TimeUnit.SECONDS));
      ByteArrayInputStream refusedBody = new ByteArrayInputStream("test".getBytes());

      try (Response refused = supportResource.postUpload(refusedBody)) {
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

  // An upload gives its place back however it ends: sent, refused by Zendesk, or over the size
  // limit. With a cap of one, each upload after these would be refused if one had kept it.
  @Test
  void testAnUploadGivesItsPlaceBackHoweverItEnds() throws Exception {
    when(supportRequestService.postAttachmentToSupport(any()))
        .thenReturn(new JsonObject())
        .thenThrow(new UnprocessableEntityException("Unprocessable"))
        .thenReturn(new JsonObject());

    try (Response sent = supportResource.postUpload(body("test"))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_CREATED, sent.getStatus());
    }
    try (Response failed = supportResource.postUpload(body("test"))) {
      assertEquals(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY, failed.getStatus());
    }
    try (Response tooLarge = supportResource.postUpload(body("tests and more"))) {
      assertEquals(413, tooLarge.getStatus());
    }
    try (Response sentAgain = supportResource.postUpload(body("test"))) {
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
    try (Response response = supportResource.postUpload(body("test"))) {
      assertEquals(503, response.getStatus());
      assertEquals("30", response.getHeaderString(HttpHeaders.RETRY_AFTER));
      assertEquals(new Error("The support service is busy.", 503), response.getEntity());
    }
  }
}
