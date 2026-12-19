package org.broadinstitute.consent.http.resources;

import com.codahale.metrics.annotation.Timed;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.google.inject.Inject;
import io.dropwizard.auth.Auth;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.service.SearchParityReplayService;
import org.broadinstitute.consent.http.service.search.parity.ReplayReport;
import org.broadinstitute.consent.http.service.search.parity.ReplayRequest;
import org.broadinstitute.consent.http.util.ContentLength;

/**
 * Replays the search pairs against the legacy and the typed search (read-only). The resource reads
 * the raw body and answers a body it cannot read with a fixed message, so that no binding value (an
 * id or an email) reaches a response or a log through a parse error. A body over {@link
 * #MAX_BODY_BYTES} gets a 413 before any of it is parsed: first on a declared {@code
 * Content-Length}, then on the bytes sent.
 */
@Path("api/dataset/search/parity-replay")
@Produces(MediaType.APPLICATION_JSON)
public class SearchParityReplayResource extends Resource {

  static final String UNREADABLE_REQUEST_MESSAGE =
      "The request is not a valid parity replay request";

  /** A request holds a pair filter and a few id bindings, so 64 KiB is far more than it needs. */
  static final int MAX_BODY_BYTES = 64 * 1024;

  static final String TOO_LARGE_MESSAGE =
      "Request body is larger than %d bytes".formatted(MAX_BODY_BYTES);

  /** Strict: no content after the request, and no fraction read as an id. */
  private static final ObjectMapper MAPPER =
      JsonMapper.builder()
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
          .build();

  private final SearchParityReplayService service;

  @Inject
  public SearchParityReplayResource(SearchParityReplayService service) {
    this.service = service;
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @RolesAllowed(ADMIN)
  @Timed
  public Response replay(
      @Auth DuosUser duosUser,
      @HeaderParam(HttpHeaders.CONTENT_LENGTH) String contentLength,
      InputStream body) {
    if (ContentLength.declared(contentLength) > MAX_BODY_BYTES) {
      return error(Response.Status.REQUEST_ENTITY_TOO_LARGE, TOO_LARGE_MESSAGE);
    }
    ReplayRequest request;
    try {
      byte[] bytes = body == null ? new byte[0] : body.readNBytes(MAX_BODY_BYTES);
      if (bytes.length == MAX_BODY_BYTES && body.read() != -1) {
        return error(Response.Status.REQUEST_ENTITY_TOO_LARGE, TOO_LARGE_MESSAGE);
      }
      String text = new String(bytes, StandardCharsets.UTF_8);
      request = text.isBlank() ? new ReplayRequest(null, null) : read(text);
    } catch (IOException | RuntimeException e) {
      // The exception message can quote the body, so only its class is logged.
      logWarn("Parity replay request rejected: " + e.getClass().getName());
      return error(Response.Status.BAD_REQUEST, UNREADABLE_REQUEST_MESSAGE);
    }
    try {
      ReplayReport report = service.replay(request, false);
      return Response.ok(MAPPER.writeValueAsString(report), MediaType.APPLICATION_JSON).build();
    } catch (Exception e) {
      return createExceptionResponse(e);
    }
  }

  private static Response error(Response.Status status, String message) {
    return Response.status(status)
        .type(MediaType.APPLICATION_JSON)
        .entity(new Error(message, status.getStatusCode()))
        .build();
  }

  /** A body of JSON {@code null} reads as null; it is not a request, so it is refused. */
  private static ReplayRequest read(String body) throws JsonProcessingException {
    ReplayRequest request = MAPPER.readValue(body, ReplayRequest.class);
    if (request == null) {
      throw new IllegalArgumentException("The body is not a JSON object");
    }
    return request;
  }
}
