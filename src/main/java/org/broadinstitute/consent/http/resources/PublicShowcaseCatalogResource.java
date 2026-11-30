package org.broadinstitute.consent.http.resources;

import com.google.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.InputStream;
import org.broadinstitute.consent.http.service.showcase.ShowcaseCatalogService;

/**
 * The anonymous, read-only Data Showcase catalog lookup (S2.2). It is outside {@code /api} and has
 * no role annotation, as {@link StatusResource} does. {@code PublicRateLimitFilter} limits it by
 * client IP. It keeps the S2.1 date, which dates a controlled dataset by its DAC approval. The
 * request handling is in {@link ShowcaseCatalogLookupResource}; {@link ShowcaseCatalogResource} is
 * the authenticated route.
 */
@Path("showcase")
public class PublicShowcaseCatalogResource extends ShowcaseCatalogLookupResource {

  @Inject
  public PublicShowcaseCatalogResource(ShowcaseCatalogService showcaseCatalogService) {
    super(showcaseCatalogService);
  }

  @POST
  @Path("datasets")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  public Response lookupDatasets(
      @HeaderParam(HttpHeaders.CONTENT_LENGTH) String contentLength, InputStream body) {
    return lookup(contentLength, body, false);
  }
}
