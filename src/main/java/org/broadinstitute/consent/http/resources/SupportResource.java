package org.broadinstitute.consent.http.resources;

import com.google.api.client.http.HttpStatusCodes;
import com.google.gson.JsonObject;
import com.google.inject.Inject;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.TimeUnit;
import org.broadinstitute.consent.http.cloudstore.UploadTooLargeException;
import org.broadinstitute.consent.http.configurations.StoreConfiguration;
import org.broadinstitute.consent.http.configurations.SupportRateLimitConfiguration;
import org.broadinstitute.consent.http.exceptions.RequestTimeoutException;
import org.broadinstitute.consent.http.filters.RequestAbort;
import org.broadinstitute.consent.http.filters.UploadSizeLimited;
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

  static final String RECEIVE_TIMEOUT_MESSAGE =
      "The attachment took too long to arrive. Please try again.";

  private final SupportRequestService supportRequestService;

  /** The largest attachment, the same limit as stored uploads (googleStore.maxUploadBytes). */
  private final long maxUploadBytes;

  /** How long an upload's body may take to arrive ({@code uploadReceiveTimeoutSeconds}). */
  private final long receiveTimeoutNanos;

  @Inject
  public SupportResource(
      SupportRequestService supportRequestService,
      StoreConfiguration storeConfiguration,
      SupportRateLimitConfiguration supportRateLimitConfiguration) {
    this.supportRequestService = supportRequestService;
    this.maxUploadBytes = storeConfiguration.getMaxUploadBytes();
    this.receiveTimeoutNanos =
        TimeUnit.SECONDS.toNanos(supportRateLimitConfiguration.getUploadReceiveTimeoutSeconds());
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
  public Response postUpload(InputStream body, @Context HttpServletRequest servletRequest) {
    try {
      byte[] content;
      // A body still arriving at the deadline is refused with a 408, even if the read is blocked
      // on chunk framing that never yields a byte. Only the read is timed, not the call to support.
      try (RequestAbort abort = RequestAbort.after(servletRequest, receiveTimeoutNanos)) {
        try {
          // Reads one byte past the limit at most, so an oversized body is never read whole. The
          // limit's bounds (StoreConfiguration) keep that within one array.
          content = body.readNBytes(Math.toIntExact(maxUploadBytes + 1));
        } catch (IOException e) {
          if (abort.ended(e)) {
            throw new RequestTimeoutException(RECEIVE_TIMEOUT_MESSAGE);
          }
          throw e;
        }
      }
      if (content.length > maxUploadBytes) {
        throw new UploadTooLargeException(maxUploadBytes);
      }
      JsonObject token = supportRequestService.postAttachmentToSupport(content);
      logInfo("Support Request Content Upload: " + content.length + " bytes");
      return Response.status(HttpStatusCodes.STATUS_CODE_CREATED).entity(token).build();
    } catch (Exception e) {
      return createExceptionResponse(e);
    }
  }
}
