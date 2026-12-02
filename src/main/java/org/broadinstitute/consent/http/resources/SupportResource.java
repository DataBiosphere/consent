package org.broadinstitute.consent.http.resources;

import com.google.api.client.http.HttpStatusCodes;
import com.google.gson.JsonObject;
import com.google.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.InputStream;
import org.broadinstitute.consent.http.cloudstore.UploadTooLargeException;
import org.broadinstitute.consent.http.configurations.StoreConfiguration;
import org.broadinstitute.consent.http.configurations.SupportRateLimitConfiguration;
import org.broadinstitute.consent.http.filters.PerClientLimiter;
import org.broadinstitute.consent.http.filters.PublicRateLimitFilter;
import org.broadinstitute.consent.http.filters.UploadSizeLimited;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.models.support.SupportRequester;
import org.broadinstitute.consent.http.models.support.TicketFields;
import org.broadinstitute.consent.http.service.SupportRequestService;

@Path("support")
public class SupportResource extends Resource {

  /**
   * The largest support request body: a ticket is a name, an email, a subject, a description, a URL
   * and attachment tokens. Larger is refused with a 413 before the body is read whole.
   */
  public static final long MAX_REQUEST_BYTES = 64_000;

  /** Seconds a client refused for having too many uploads in progress is told to wait. */
  static final int CLIENT_UPLOADS_RETRY_AFTER_SECONDS = 10;

  static final String CLIENT_UPLOADS_MESSAGE =
      "You are already uploading attachments. Please wait for them to finish.";

  private final SupportRequestService supportRequestService;

  /** The largest attachment, the same limit as stored uploads (googleStore.maxUploadBytes). */
  private final long maxUploadBytes;

  /**
   * Uploads in progress for each client IP ({@code
   * rateLimit.support.maxConcurrentUploadsPerClient}), so one client can't hold every upload a pod
   * will take. Application registers one instance of this resource, so the limit is per pod.
   */
  private final PerClientLimiter clientUploads;

  @Inject
  public SupportResource(
      SupportRequestService supportRequestService,
      StoreConfiguration storeConfiguration,
      SupportRateLimitConfiguration supportRateLimitConfiguration) {
    this.supportRequestService = supportRequestService;
    this.maxUploadBytes = storeConfiguration.getMaxUploadBytes();
    this.clientUploads =
        new PerClientLimiter(supportRateLimitConfiguration.getMaxConcurrentUploadsPerClient());
  }

  @POST
  @Path("request")
  @UploadSizeLimited(maxBytes = MAX_REQUEST_BYTES)
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  public Response postRequest(String body) {
    try {
      JsonObject request =
          supportRequestService.submitTicket(
              TicketFields.fromJson(body), SupportRequester.unverified());
      return Response.status(HttpStatusCodes.STATUS_CODE_CREATED).entity(request).build();
    } catch (Exception e) {
      return createExceptionResponse(e);
    }
  }

  @POST
  @Path("upload")
  @UploadSizeLimited
  @Consumes("application/binary")
  @Produces(MediaType.APPLICATION_JSON)
  public Response postUpload(InputStream body, @Context ContainerRequestContext request) {
    // The key PublicRateLimitFilter limited this request by. It sets one on every support request;
    // without one, as only a misconfigured server would have, the upload is not limited by client.
    String client =
        request.getProperty(PublicRateLimitFilter.CLIENT_IP_PROPERTY) instanceof String key
            ? key
            : null;
    if (client == null) {
      logWarn("Support upload has no client key; not limited by client");
    } else if (!clientUploads.tryAcquire(client)) {
      // Refused before the body is read.
      logWarn("Support upload refused: client " + client + " has too many uploads in progress");
      return Response.status(Response.Status.TOO_MANY_REQUESTS)
          .type(MediaType.APPLICATION_JSON)
          .header(HttpHeaders.RETRY_AFTER, CLIENT_UPLOADS_RETRY_AFTER_SECONDS)
          .entity(
              new Error(CLIENT_UPLOADS_MESSAGE, Response.Status.TOO_MANY_REQUESTS.getStatusCode()))
          .build();
    }
    try {
      // Reads one byte past the limit at most, so an oversized body is never read whole. The
      // limit's bounds (StoreConfiguration) keep that within one array.
      byte[] content = body.readNBytes(Math.toIntExact(maxUploadBytes + 1));
      if (content.length > maxUploadBytes) {
        throw new UploadTooLargeException(maxUploadBytes);
      }
      JsonObject token = supportRequestService.postAttachmentToSupport(content);
      logInfo("Support Request Content Upload: " + content.length + " bytes");
      return Response.status(HttpStatusCodes.STATUS_CODE_CREATED).entity(token).build();
    } catch (Exception e) {
      return createExceptionResponse(e);
    } finally {
      if (client != null) {
        clientUploads.release(client);
      }
    }
  }
}
