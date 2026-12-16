package org.broadinstitute.consent.http.resources;

import com.codahale.metrics.annotation.Timed;
import com.google.gson.Gson;
import com.google.inject.Inject;
import io.dropwizard.auth.Auth;
import jakarta.annotation.security.PermitAll;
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
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.service.TypedSearchService;
import org.broadinstitute.consent.http.service.search.TypedSearchException;
import org.broadinstitute.consent.http.util.ContentLength;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.eclipse.jetty.http.HttpException;

/**
 * The typed search endpoint (docs/plans/typed-search-contract.md). It maps each of its errors
 * itself rather than through {@link Resource#createExceptionResponse}, which logs exception
 * messages that can hold the search text and echoes unknown ones in a 500.
 *
 * <p>The resource reads the raw body, so a body over the limit gets a 413 before any of it is
 * parsed: first on a declared {@code Content-Length}, then on the bytes sent.
 */
@Path("api/search")
public class TypedSearchResource extends Resource {

  static final String SERVER_ERROR_MESSAGE = "Search failed";
  static final String UNREADABLE_BODY_MESSAGE = "Request body could not be read";

  private static final Gson GSON = GsonUtil.getInstance();

  private final TypedSearchService typedSearchService;

  @Inject
  public TypedSearchResource(TypedSearchService typedSearchService) {
    this.typedSearchService = typedSearchService;
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @PermitAll
  @Timed
  public Response search(
      @Auth DuosUser duosUser,
      @HeaderParam(HttpHeaders.CONTENT_LENGTH) String contentLength,
      InputStream body) {
    int maxBytes = typedSearchService.maxBodyBytes();
    String tooLarge = "Request body is larger than %d bytes".formatted(maxBytes);
    try {
      if (ContentLength.declared(contentLength) > maxBytes) {
        return error(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), tooLarge);
      }
      byte[] bytes;
      boolean larger;
      try {
        bytes = body.readNBytes(maxBytes);
        larger = bytes.length == maxBytes && body.read() != -1;
      } catch (IOException | HttpException.RuntimeException e) {
        // The client stopped or broke the body while it was read.
        return error(Response.Status.BAD_REQUEST.getStatusCode(), UNREADABLE_BODY_MESSAGE);
      }
      if (larger) {
        return error(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), tooLarge);
      }
      Object response = typedSearchService.search(duosUser.getUser(), bytes);
      return Response.ok(GSON.toJson(response), MediaType.APPLICATION_JSON).build();
    } catch (TypedSearchException e) {
      return error(e.status(), e.getMessage());
    } catch (RuntimeException e) {
      logWarn("Typed search failed: " + e.getClass().getName());
      return error(Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), SERVER_ERROR_MESSAGE);
    }
  }

  private static Response error(int status, String message) {
    return Response.status(status)
        .type(MediaType.APPLICATION_JSON)
        .entity(new Error(message, status))
        .build();
  }
}
