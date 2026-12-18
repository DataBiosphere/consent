package org.broadinstitute.consent.http.resources;

import com.codahale.metrics.annotation.Timed;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.inject.Inject;
import io.dropwizard.auth.Auth;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.service.SearchParityReplayService;
import org.broadinstitute.consent.http.service.search.parity.ReplayReport;
import org.broadinstitute.consent.http.service.search.parity.ReplayRequest;

/**
 * Replays the search pairs against the legacy and the typed search (read-only). The resource reads
 * the raw body and answers a body it cannot read with a fixed message, so that no binding value (an
 * id or an email) reaches a response or a log through a parse error.
 */
@Path("api/dataset/search/parity-replay")
@Produces(MediaType.APPLICATION_JSON)
public class SearchParityReplayResource extends Resource {

  static final String UNREADABLE_REQUEST_MESSAGE =
      "The request is not a valid parity replay request";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final SearchParityReplayService service;

  @Inject
  public SearchParityReplayResource(SearchParityReplayService service) {
    this.service = service;
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @RolesAllowed(ADMIN)
  @Timed
  public Response replay(@Auth DuosUser duosUser, String body) {
    ReplayRequest request;
    try {
      request = body == null || body.isBlank() ? new ReplayRequest(null, null) : read(body);
    } catch (JsonProcessingException | RuntimeException e) {
      // The exception message can quote the body, so only its class is logged.
      logWarn("Parity replay request rejected: " + e.getClass().getName());
      return Response.status(Response.Status.BAD_REQUEST)
          .type(MediaType.APPLICATION_JSON)
          .entity(
              new Error(UNREADABLE_REQUEST_MESSAGE, Response.Status.BAD_REQUEST.getStatusCode()))
          .build();
    }
    try {
      ReplayReport report = service.replay(request, false);
      return Response.ok(MAPPER.writeValueAsString(report), MediaType.APPLICATION_JSON).build();
    } catch (Exception e) {
      return createExceptionResponse(e);
    }
  }

  private static ReplayRequest read(String body) throws JsonProcessingException {
    return MAPPER.readValue(body, ReplayRequest.class);
  }
}
