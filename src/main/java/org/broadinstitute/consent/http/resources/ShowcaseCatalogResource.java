package org.broadinstitute.consent.http.resources;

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
import java.io.InputStream;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.service.showcase.ShowcaseCatalogService;

/**
 * The Data Showcase catalog lookup for a signed-in user (DT-4499). It takes the same request and
 * gives the same fields as the anonymous {@link PublicShowcaseCatalogResource}, with one
 * difference: it dates every dataset by {@code create_date}, which these users can already read,
 * and not by DAC approval. The roles are those of {@code GET /api/dac}, so the caller sees nothing
 * that it cannot already read through other {@code /api} routes. {@code RateLimitFilter} limits it
 * per user, in the same budget as the rest of {@code /api}.
 */
@Path("api/showcase")
public class ShowcaseCatalogResource extends ShowcaseCatalogLookupResource {

  @Inject
  public ShowcaseCatalogResource(ShowcaseCatalogService showcaseCatalogService) {
    super(showcaseCatalogService);
  }

  @POST
  @Path("datasets")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @RolesAllowed({ADMIN, MEMBER, CHAIRPERSON, RESEARCHER})
  public Response lookupDatasets(
      @Auth DuosUser duosUser,
      @HeaderParam(HttpHeaders.CONTENT_LENGTH) String contentLength,
      InputStream body) {
    return lookup(contentLength, body, true);
  }
}
