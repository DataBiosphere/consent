package org.broadinstitute.consent.http.resources;

import com.google.gson.Gson;
import com.google.inject.Inject;
import io.dropwizard.auth.Auth;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.service.ElasticSearchRestoreService;
import org.broadinstitute.consent.http.util.gson.GsonUtil;

@Path("api/dataset/index/restore")
@Produces(MediaType.APPLICATION_JSON)
public class ElasticSearchRestoreResource extends Resource {

  // The last page's null nextAfterDatasetId is part of the contract, so nulls are written.
  private static final Gson NULL_SERIALIZING_GSON = GsonUtil.getNullSerializingInstance();

  static final int DEFAULT_SEND_LIMIT = 100;
  static final int MAX_SEND_LIMIT = 500;

  private final ElasticSearchRestoreService service;

  @Inject
  public ElasticSearchRestoreResource(ElasticSearchRestoreService service) {
    this.service = service;
  }

  @POST
  @RolesAllowed(ADMIN)
  public Response send(
      @Auth DuosUser duosUser,
      @QueryParam("afterDatasetId") String afterDatasetId,
      @QueryParam("limit") String limit) {
    try {
      int pageSize = parseIntParam("limit", limit, DEFAULT_SEND_LIMIT);
      if (pageSize < 1 || pageSize > MAX_SEND_LIMIT) {
        throw new BadRequestException("limit must be from 1 to %d".formatted(MAX_SEND_LIMIT));
      }
      var page =
          service.send(
              duosUser.getUser(), parseIntParam("afterDatasetId", afterDatasetId, 0), pageSize);
      return Response.ok(NULL_SERIALIZING_GSON.toJson(page), MediaType.APPLICATION_JSON).build();
    } catch (Exception e) {
      return createExceptionResponse(e);
    }
  }

  @DELETE
  @Path("/extra-documents")
  @RolesAllowed(ADMIN)
  public Response deleteExtraDocuments(@Auth DuosUser duosUser) {
    try {
      return Response.ok(
              NULL_SERIALIZING_GSON.toJson(service.prune(duosUser.getUser())),
              MediaType.APPLICATION_JSON)
          .build();
    } catch (Exception e) {
      return createExceptionResponse(e);
    }
  }
}
