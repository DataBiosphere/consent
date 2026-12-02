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
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import org.apache.commons.io.IOUtils;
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

  private final HttpClientUtil clientUtil;
  private final ServicesConfiguration configuration;
  private final TicketFactory ticketFactory;

  @Inject
  public SupportRequestService(
      HttpClientUtil clientUtil, TicketFactory ticketFactory, ServicesConfiguration configuration) {
    this.clientUtil = clientUtil;
    this.configuration = configuration;
    this.ticketFactory = ticketFactory;
  }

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
      GenericUrl genericUrl = new GenericUrl(configuration.postSupportUploadUrl());
      ByteArrayContent byteContent = new ByteArrayContent("application/binary", content);
      HttpRequest request = clientUtil.buildUnAuthedPostRequest(genericUrl, byteContent);
      HttpResponse response = clientUtil.executeRequest(request);

      if (!response.isSuccessStatusCode()) {
        throw zendeskError(response, "Error sending attachment to support: ");
      }
      String responseContent = IOUtils.toString(response.getContent(), Charset.defaultCharset());
      JsonObject obj = GsonUtil.getInstance().fromJson(responseContent, JsonObject.class);
      if (obj != null && obj.get("upload") != null) {
        return obj.get("upload").getAsJsonObject();
      } else {
        var errorException =
            new ServerErrorException(
                response.getStatusMessage(), HttpStatusCodes.STATUS_CODE_SERVER_ERROR);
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
        throw zendeskError(response, "Error posting ticket to support: ");
      }
      return ticketFactory.parseZendeskResponse(
          IOUtils.toString(response.getContent(), Charset.defaultCharset()));
    }
    throw new BadRequestException("Not configured to send support requests");
  }

  /**
   * The error for a Zendesk response that did not succeed. The requests are sent with {@code
   * executeRequest}, so every status reaches this. A 422 is the client's content. A 429 means
   * Zendesk is limiting Consent's calls, so the client gets a 503 and Zendesk's {@code
   * Retry-After}. Any other status, such as a 401 or 404, is Consent's fault and a server error: a
   * {@link ServerErrorException} takes only a 5xx status, so the 4xx can't be passed to it.
   */
  private RuntimeException zendeskError(HttpResponse response, String context) {
    int status = response.getStatusCode();
    return switch (status) {
      case HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY ->
          // The exception's message names the call: "<context>Unprocessable Entity".
          logged(
              "Zendesk answered 422:",
              new UnprocessableEntityException(context + response.getStatusMessage()));
      case TOO_MANY_REQUESTS ->
          // The exception's message is the client's, so the log line names the call.
          logged(
              context + status,
              new ServiceUnavailableException(
                  SUPPORT_BUSY_MESSAGE, retryAfterSeconds(response.getHeaders().getRetryAfter())));
      // Not logged here: Resource logs an unmapped error and sends it to Sentry itself.
      default ->
          new ServerErrorException(
              context + status + " " + response.getStatusMessage(),
              HttpStatusCodes.STATUS_CODE_SERVER_ERROR);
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
