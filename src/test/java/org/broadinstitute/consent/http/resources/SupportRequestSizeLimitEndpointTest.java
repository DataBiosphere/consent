package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import io.dropwizard.auth.AuthValueFactoryProvider;
import io.dropwizard.testing.junit5.DropwizardExtensionsSupport;
import io.dropwizard.testing.junit5.ResourceExtension;
import jakarta.annotation.Priority;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.Priorities;
import jakarta.ws.rs.client.Entity;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.SecurityContext;
import java.security.Principal;
import org.broadinstitute.consent.http.configurations.StoreConfiguration;
import org.broadinstitute.consent.http.configurations.SupportRateLimitConfiguration;
import org.broadinstitute.consent.http.filters.UploadSizeLimitFeature;
import org.broadinstitute.consent.http.mappers.RequestTooLargeExceptionMapper;
import org.broadinstitute.consent.http.mappers.TemplateTooLargeExceptionMapper;
import org.broadinstitute.consent.http.models.AuthUser;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.service.SupportRequestService;
import org.broadinstitute.consent.http.service.UserService;
import org.broadinstitute.consent.http.util.gson.JerseyGsonProvider;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * Routes support requests through Jersey with the providers the application registers, so the 413
 * is shown to come before the resource reads the body: a unit test calling the resource with a
 * {@code String} can't show that, since the body has already been read whole.
 */
@ExtendWith(DropwizardExtensionsSupport.class)
class SupportRequestSizeLimitEndpointTest {

  private static final SupportRequestService SUPPORT_SERVICE = mock(SupportRequestService.class);
  private static final UserService USER_SERVICE = mock(UserService.class);

  private static final ResourceExtension RESOURCE =
      ResourceExtension.builder()
          .addResource(
              new SupportResource(
                  SUPPORT_SERVICE, new StoreConfiguration(), new SupportRateLimitConfiguration()))
          .addResource(new SignedInSupportResource(SUPPORT_SERVICE, USER_SERVICE))
          .addProvider(new SignedIn())
          .addProvider(new AuthValueFactoryProvider.Binder<>(AuthUser.class))
          .addProvider(JerseyGsonProvider.class)
          .addProvider(new UploadSizeLimitFeature(new StoreConfiguration().getMaxUploadBytes()))
          .addProvider(RequestTooLargeExceptionMapper.class)
          .addProvider(TemplateTooLargeExceptionMapper.class)
          .build();

  private static final Error TOO_LARGE =
      new Error("Request is too large. Max size is: 0.064 MB", 413);

  @BeforeEach
  void setUp() throws Exception {
    reset(SUPPORT_SERVICE, USER_SERVICE);
    when(SUPPORT_SERVICE.submitTicket(any(), any())).thenReturn(new JsonObject());
    when(USER_SERVICE.findUserByEmail(any())).thenThrow(new NotFoundException());
  }

  @ParameterizedTest
  @ValueSource(strings = {"support/request", "api/support/request"})
  void testARequestAtTheLimitIsSubmitted(String path) throws Exception {
    String body = request((int) SupportResource.MAX_REQUEST_BYTES);

    try (Response response = post(path, body, null)) {
      assertEquals(201, response.getStatus());
    }
    verify(SUPPORT_SERVICE).submitTicket(any(), any());
  }

  // A declared length past the limit is refused before a byte of the body is read.
  @ParameterizedTest
  @ValueSource(strings = {"support/request", "api/support/request"})
  void testARequestDeclaringMoreThanTheLimitIsRefused(String path) throws Exception {
    String body = request((int) SupportResource.MAX_REQUEST_BYTES + 1);

    try (Response response = post(path, body, Integer.toString(body.length()))) {
      assertEquals(413, response.getStatus());
      assertEquals(TOO_LARGE, response.readEntity(Error.class));
    }
    verify(SUPPORT_SERVICE, never()).submitTicket(any(), any());
  }

  // A body longer than its declared length stops at the limit as Jersey reads it, and is still a
  // 413: not the 400 or 500 a failed JSON read would give. The in-memory container passes the whole
  // body on, so this exercises the bound on the stream; Jetty would cut the body at its declared
  // length instead. BoundedUploadJettyTest sends a JSON body chunked to a real server.
  @ParameterizedTest
  @ValueSource(strings = {"support/request", "api/support/request"})
  void testARequestUnderstatingItsLengthIsRefused(String path) throws Exception {
    String body = request((int) SupportResource.MAX_REQUEST_BYTES * 4);

    try (Response response = post(path, body, "100")) {
      assertEquals(413, response.getStatus());
      assertEquals(TOO_LARGE, response.readEntity(Error.class));
    }
    verify(SUPPORT_SERVICE, never()).submitTicket(any(), any());
  }

  // The limit counts bytes, not characters: 40,000 characters, most of them two bytes in UTF-8.
  @ParameterizedTest
  @ValueSource(strings = {"support/request", "api/support/request"})
  void testTheLimitCountsBytes(String path) throws Exception {
    String body = request(40_000).replace('x', 'é');
    try (Response response = post(path, body, null)) {
      assertEquals(TOO_LARGE, response.readEntity(Error.class));
    }
    verify(SUPPORT_SERVICE, never()).submitTicket(any(), any());
  }

  /** A valid support request of exactly {@code bytes} bytes, padded in its description. */
  private static String request(int bytes) {
    String template =
        """
        {"name":"Ada","type":"QUESTION","email":"ada@example.org","subject":"Help",\
        "url":"https://example.com","uploads":[],"description":"%s"}""";
    String body = template.formatted("");
    return template.formatted("x".repeat(bytes - body.length()));
  }

  private static Response post(String path, String body, String declaredLength) {
    var request = RESOURCE.target(path).request();
    if (declaredLength != null) {
      request = request.header(HttpHeaders.CONTENT_LENGTH, declaredLength);
    }
    return request.post(Entity.entity(body, MediaType.APPLICATION_JSON_TYPE));
  }

  /**
   * Signs every request in, as the sidecar does for /api, so the signed-in route can be reached.
   */
  @Priority(Priorities.AUTHENTICATION)
  private static class SignedIn implements ContainerRequestFilter {
    @Override
    public void filter(ContainerRequestContext requestContext) {
      AuthUser user = new AuthUser().setEmail("ada@example.org");
      requestContext.setSecurityContext(
          new SecurityContext() {
            @Override
            public Principal getUserPrincipal() {
              return user;
            }

            @Override
            public boolean isUserInRole(String role) {
              return true;
            }

            @Override
            public boolean isSecure() {
              return true;
            }

            @Override
            public String getAuthenticationScheme() {
              return "Bearer";
            }
          });
    }
  }
}
