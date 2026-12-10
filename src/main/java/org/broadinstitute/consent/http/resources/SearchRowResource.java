package org.broadinstitute.consent.http.resources;

import com.google.inject.Inject;
import io.dropwizard.auth.Auth;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.service.SearchRowService;

@Path("api/dataset/index/search-rows")
@Produces(MediaType.APPLICATION_JSON)
public class SearchRowResource extends Resource {

  static final int DEFAULT_REBUILD_LIMIT = 20;
  static final int MAX_REBUILD_LIMIT = 100;

  private final SearchRowService service;

  @Inject
  public SearchRowResource(SearchRowService service) {
    this.service = service;
  }

  @GET
  @Path("/check")
  @RolesAllowed(ADMIN)
  public Response check(@Auth DuosUser duosUser) {
    try {
      return Response.ok(service.check()).build();
    } catch (Exception e) {
      return createExceptionResponse(e);
    }
  }

  @POST
  @RolesAllowed(ADMIN)
  public Response rebuild(
      @Auth DuosUser duosUser,
      @QueryParam("afterDatasetId") String afterDatasetId,
      @QueryParam("limit") String limit) {
    try {
      int pageSize = parseInt("limit", limit, DEFAULT_REBUILD_LIMIT);
      if (pageSize < 1 || pageSize > MAX_REBUILD_LIMIT) {
        throw new BadRequestException("limit must be from 1 to %d".formatted(MAX_REBUILD_LIMIT));
      }
      return Response.ok(
              service.rebuild(
                  duosUser.getUser(), parseInt("afterDatasetId", afterDatasetId, 0), pageSize))
          .build();
    } catch (Exception e) {
      return createExceptionResponse(e);
    }
  }

  private static int parseInt(String name, String value, int absent) {
    if (value == null) {
      return absent;
    }
    try {
      return Integer.parseInt(value);
    } catch (NumberFormatException e) {
      throw new BadRequestException(name + " must be an integer", e);
    }
  }
}
