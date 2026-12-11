package org.broadinstitute.consent.http.resources;

import com.google.inject.Inject;
import io.dropwizard.auth.Auth;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.service.SearchRowService;

@Path("api/dataset/index/search-rows")
@Produces(MediaType.APPLICATION_JSON)
public class SearchRowResource extends Resource {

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
}
