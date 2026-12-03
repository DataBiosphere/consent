package org.broadinstitute.consent.http.service;

import com.google.api.client.http.ByteArrayContent;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpResponse;
import com.google.api.client.http.HttpStatusCodes;
import com.google.gson.JsonObject;
import com.google.inject.Inject;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.ServiceUnavailableException;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.apache.commons.io.IOUtils;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.broadinstitute.consent.http.configurations.ServicesConfiguration;
import org.broadinstitute.consent.http.exceptions.UnprocessableEntityException;
import org.broadinstitute.consent.http.models.support.DuosTicket;
import org.broadinstitute.consent.http.models.support.SupportRequester;
import org.broadinstitute.consent.http.models.support.TicketFactory;
import org.broadinstitute.consent.http.models.support.TicketFields;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.broadinstitute.consent.http.util.HttpClientUtil;
import org.broadinstitute.consent.http.util.gson.GsonUtil;

public class SupportRequestService implements ConsentLogger {

  static final String SUPPORT_BUSY_MESSAGE =
      "The support service is busy. Please try again in a few minutes.";

  private static final int TOO_MANY_REQUESTS = 429;

  /**
   * How long an attachment's call to Zendesk may take, from connecting to reading the answer. Each
   * upload holds its attachment in memory and its place under the upload cap until the call ends,
   * so a Zendesk that stops reading must not hold them for good. Long enough to send a 25 MB
   * attachment at under 1 MB a second.
   */
  static final Duration UPLOAD_DEADLINE = Duration.ofSeconds(60);

  private final HttpClientUtil clientUtil;
  private final ServicesConfiguration configuration;
  private final TicketFactory ticketFactory;
  private final Duration uploadDeadline;

  @Inject
  public SupportRequestService(
      HttpClientUtil clientUtil, TicketFactory ticketFactory, ServicesConfiguration configuration) {
    this(clientUtil, ticketFactory, configuration, UPLOAD_DEADLINE);
  }

  SupportRequestService(
      HttpClientUtil clientUtil,
      TicketFactory ticketFactory,
      ServicesConfiguration configuration,
      Duration uploadDeadline) {
    this.clientUtil = clientUtil;
    this.configuration = configuration;
    this.ticketFactory = ticketFactory;
    this.uploadDeadline = uploadDeadline;
  }

  /** Zendesk's answer to an attachment, read whole within the upload's deadline. */
  private record ZendeskResponse(int code, String reason, String retryAfter, String content) {}

  /**
   * Submit binary content to Zendesk as an attachment. The token in the response can be used in a
   * subsequent ticket submission.
   *
   * @param content Binary attachment content
   * @return JsonObject with a "token" key containing the file upload token
   * @throws Exception The exception
   */
  public JsonObject postAttachmentToSupport(byte[] content) throws Exception {
    if (configuration.isActivateSupportNotifications()) {
      HttpPost request = new HttpPost(configuration.postSupportUploadUrl());
      request.setHeader("X-App-ID", "DUOS");
      request.setEntity(new ByteArrayEntity(content, ContentType.create("application/binary")));
      ZendeskResponse response;
      try {
        response =
            clientUtil.executeWithDeadline(
                request,
                uploadDeadline,
                answer ->
                    new ZendeskResponse(
                        answer.getCode(),
                        answer.getReasonPhrase(),
                        answer.getFirstHeader("Retry-After") == null
                            ? null
                            : answer.getFirstHeader("Retry-After").getValue(),
                        answer.getEntity() == null
                            ? ""
                            : EntityUtils.toString(answer.getEntity(), StandardCharsets.UTF_8)));
      } catch (IOException | IllegalStateException e) {
        // Failed, or cancelled at the deadline. A cancel that comes while a connection is being
        // leased or opened ends in an IllegalStateException (a CancellationException is one).
        String errorMessage = "Error sending attachment to support: " + e.getMessage();
        var errorException =
            new ServerErrorException(errorMessage, HttpStatusCodes.STATUS_CODE_SERVER_ERROR);
        logException(errorMessage, e);
        throw errorException;
      }

      if (response.code() < 200 || response.code() >= 300) {
        throw zendeskError(
            response.code(),
            response.reason(),
            response.retryAfter(),
            "Error sending attachment to support: ");
      }
      String responseContent = response.content();
      JsonObject obj = GsonUtil.getInstance().fromJson(responseContent, JsonObject.class);
      if (obj != null && obj.get("upload") != null) {
        return obj.get("upload").getAsJsonObject();
      } else {
        var errorException =
            new ServerErrorException(response.reason(), HttpStatusCodes.STATUS_CODE_SERVER_ERROR);
        String errorMessage = "Error reading attachment response content: " + responseContent;
        logException(errorMessage, errorException);
        throw errorException;
      }
    }
    throw new BadRequestException("Not configured to send support attachments");
  }

  /**
   * Submit a new ticket to Broad's Zendesk instance
   *
   * @param ticket An instance of DuosTicket
   * @return The response
   * @throws Exception The exception
   */
  public JsonObject postTicketToSupport(DuosTicket ticket) throws Exception {
    return postTicket(ticket);
  }

  /**
   * Builds the ticket, noting who sent it, and sends it to Zendesk. Shared by the open and the
   * signed-in support routes.
   */
  public JsonObject submitTicket(TicketFields ticketFields, SupportRequester requester)
      throws Exception {
    DuosTicket ticket = TicketFactory.createTicket(ticketFields, requester);
    logInfo("Support Request Ticket: " + ticket);
    return postTicket(ticket);
  }

  private JsonObject postTicket(DuosTicket ticket) throws Exception {
    if (configuration.isActivateSupportNotifications()) {
      GenericUrl genericUrl = new GenericUrl(configuration.postSupportRequestUrl());
      ByteArrayContent content =
          new ByteArrayContent(
              "application/json", ticket.toString().getBytes(StandardCharsets.UTF_8));
      HttpRequest request = clientUtil.buildUnAuthedPostRequest(genericUrl, content);
      HttpResponse response = clientUtil.executeRequest(request);

      if (!response.isSuccessStatusCode()) {
        throw zendeskError(
            response.getStatusCode(),
            response.getStatusMessage(),
            response.getHeaders().getRetryAfter(),
            "Error posting ticket to support: ");
      }
      return ticketFactory.parseZendeskResponse(
          IOUtils.toString(response.getContent(), Charset.defaultCharset()));
    }
    throw new BadRequestException("Not configured to send support requests");
  }

  /**
   * The error for a Zendesk response that did not succeed. Tickets are sent with {@code
   * executeRequest} and attachments with {@code executeWithDeadline}, so every status reaches this.
   * A 422 is the client's content. A 429 means Zendesk is limiting Consent's calls, so the client
   * gets a 503 and Zendesk's {@code Retry-After}. Any other status, such as a 401 or 404, is
   * Consent's fault and a server error: a {@link ServerErrorException} takes only a 5xx status, so
   * the 4xx can't be passed to it.
   */
  private RuntimeException zendeskError(
      int status, String reason, String retryAfter, String context) {
    return switch (status) {
      case HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY ->
          // The exception's message names the call: "<context>Unprocessable Entity".
          logged("Zendesk answered 422:", new UnprocessableEntityException(context + reason));
      case TOO_MANY_REQUESTS ->
          // The exception's message is the client's, so the log line names the call.
          logged(
              context + status,
              new ServiceUnavailableException(SUPPORT_BUSY_MESSAGE, retryAfterSeconds(retryAfter)));
      // Not logged here: Resource logs an unmapped error and sends it to Sentry itself.
      default ->
          new ServerErrorException(
              context + status + " " + reason, HttpStatusCodes.STATUS_CODE_SERVER_ERROR);
    };
  }

  // Logs an error that Resource answers without logging, and sends it to Sentry once.
  private RuntimeException logged(String message, RuntimeException e) {
    logException(message, e);
    return e;
  }

  /** Zendesk's Retry-After in seconds, or null when it sent none, or a date instead. */
  static Long retryAfterSeconds(String retryAfter) {
    if (retryAfter == null || !retryAfter.trim().matches("\\d{1,9}")) {
      return null;
    }
    return Long.parseLong(retryAfter.trim());
  }
}
