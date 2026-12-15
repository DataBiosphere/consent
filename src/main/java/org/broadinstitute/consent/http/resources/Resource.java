package org.broadinstitute.consent.http.resources;

import com.google.api.client.http.HttpStatusCodes;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;
import com.google.gson.Strictness;
import com.google.gson.stream.MalformedJsonException;
import io.sentry.Sentry;
import io.sentry.SentryEvent;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.ServiceUnavailableException;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import jakarta.ws.rs.core.StreamingOutput;
import java.io.IOException;
import java.io.InputStream;
import java.sql.SQLException;
import java.sql.SQLSyntaxErrorException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.apache.commons.io.IOUtils;
import org.apache.commons.lang3.tuple.ImmutablePair;
import org.broadinstitute.consent.http.cloudstore.UploadTooLargeException;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.exceptions.LibraryCardRequiredException;
import org.broadinstitute.consent.http.exceptions.NIHComplianceRuleException;
import org.broadinstitute.consent.http.exceptions.RequestTimeoutException;
import org.broadinstitute.consent.http.exceptions.SamAzureB2CException;
import org.broadinstitute.consent.http.exceptions.SubmittedDARCannotBeEditedException;
import org.broadinstitute.consent.http.exceptions.UnknownIdentifierException;
import org.broadinstitute.consent.http.exceptions.UnprocessableEntityException;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.models.SubmissionApproval;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.search.DatasetFilterException;
import org.broadinstitute.consent.http.service.search.SearchFieldException;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.glassfish.jersey.media.multipart.ContentDisposition;
import org.glassfish.jersey.media.multipart.FormDataBodyPart;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.owasp.fileio.FileValidator;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;
import org.slf4j.LoggerFactory;

/**
 * Created by egolin on 9/17/14.
 *
 * <p>Abstract superclass for all Resources.
 */
public abstract class Resource implements ConsentLogger {

  // Resource based role names
  public static final String ADMIN = "Admin";
  public static final String ALUMNI = "Alumni";
  public static final String CHAIRPERSON = "Chairperson";
  public static final String MEMBER = "Member";
  public static final String RESEARCHER = "Researcher";
  public static final String SERVICE_ACCOUNT = "ServiceAccount";
  // nosemgrep
  public static final String SIGNINGOFFICIAL = "SigningOfficial";
  public static final String DATASUBMITTER = "DataSubmitter";
  public static final String ITDIRECTOR = "ITDirector";

  // NOTE: implement more Postgres vendor codes as we encounter them
  private static final Map<String, ImmutablePair<Integer, String>> vendorCodeStatusMap =
      Map.ofEntries(
          Map.entry(
              PSQLState.UNKNOWN_STATE.getState(),
              ImmutablePair.of(
                  Response.Status.INTERNAL_SERVER_ERROR.getStatusCode(), "Database error")),
          Map.entry(
              PSQLState.UNIQUE_VIOLATION.getState(),
              ImmutablePair.of(Response.Status.CONFLICT.getStatusCode(), "Database conflict")),
          Map.entry(
              "40P01",
              ImmutablePair.of(
                  Response.Status.CONFLICT.getStatusCode(),
                  "Another change held the same data. Try again.")),
          Map.entry(
              "22021",
              ImmutablePair.of(
                  Response.Status.BAD_REQUEST.getStatusCode(), "Invalid byte sequence")));
  private static final Map<Class<? extends Throwable>, ExceptionHandler> DISPATCH = new HashMap<>();

  static {
    DISPATCH.put(
        SubmittedDARCannotBeEditedException.class,
        e ->
            Response.status(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY))
                .build());
    DISPATCH.put(
        LibraryCardRequiredException.class,
        e ->
            Response.status(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY))
                .build());
    DISPATCH.put(
        NIHComplianceRuleException.class,
        e ->
            Response.status(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY))
                .build());
    DISPATCH.put(
        ConsentConflictException.class,
        e ->
            Response.status(Response.Status.CONFLICT)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.CONFLICT.getStatusCode()))
                .build());
    DISPATCH.put(
        SamAzureB2CException.class,
        e ->
            Response.status(Response.Status.CONFLICT)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.CONFLICT.getStatusCode()))
                .build());
    DISPATCH.put(
        UnprocessableEntityException.class,
        e ->
            Response.status(HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), HttpStatusCodes.STATUS_CODE_UNPROCESSABLE_ENTITY))
                .build());
    DISPATCH.put(
        UnsupportedOperationException.class,
        e ->
            Response.status(Response.Status.CONFLICT)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.CONFLICT.getStatusCode()))
                .build());
    DISPATCH.put(
        IllegalArgumentException.class,
        e ->
            Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.BAD_REQUEST.getStatusCode()))
                .build());
    DISPATCH.put(
        IOException.class,
        e ->
            Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.BAD_REQUEST.getStatusCode()))
                .build());
    // A search request that names a key the field registry denies (typed search contract).
    // This entry is a fallback only. The search endpoint must map its exceptions itself and must
    // not call createExceptionResponse, which logs the exception message (contract, section 9).
    DISPATCH.put(
        SearchFieldException.class,
        e ->
            Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.BAD_REQUEST.getStatusCode()))
                .build());
    DISPATCH.put(
        DatasetFilterException.class,
        e ->
            Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.BAD_REQUEST.getStatusCode()))
                .build());
    DISPATCH.put(
        BadRequestException.class,
        e ->
            Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.BAD_REQUEST.getStatusCode()))
                .build());
    DISPATCH.put(
        UploadTooLargeException.class,
        e ->
            Response.status(Response.Status.REQUEST_ENTITY_TOO_LARGE)
                .type(MediaType.APPLICATION_JSON)
                .entity(
                    new Error(
                        e.getMessage(), Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode()))
                .build());
    // An upstream service is limiting Consent's calls; the client may retry after Retry-After.
    DISPATCH.put(
        ServiceUnavailableException.class,
        e ->
            Response.status(Response.Status.SERVICE_UNAVAILABLE)
                .type(MediaType.APPLICATION_JSON)
                .header(
                    HttpHeaders.RETRY_AFTER,
                    ((ServiceUnavailableException) e)
                        .getResponse()
                        .getHeaderString(HttpHeaders.RETRY_AFTER))
                .entity(
                    new Error(e.getMessage(), Response.Status.SERVICE_UNAVAILABLE.getStatusCode()))
                .build());
    DISPATCH.put(
        RequestTimeoutException.class,
        e ->
            Response.status(Response.Status.REQUEST_TIMEOUT)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.REQUEST_TIMEOUT.getStatusCode()))
                .build());
    DISPATCH.put(
        MalformedJsonException.class,
        e ->
            Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.BAD_REQUEST.getStatusCode()))
                .build());
    DISPATCH.put(
        JsonSyntaxException.class,
        e ->
            Response.status(Response.Status.BAD_REQUEST)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.BAD_REQUEST.getStatusCode()))
                .build());
    DISPATCH.put(
        NotAuthorizedException.class,
        e ->
            Response.status(Response.Status.UNAUTHORIZED)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.UNAUTHORIZED.getStatusCode()))
                .build());
    DISPATCH.put(
        ForbiddenException.class,
        e ->
            Response.status(Response.Status.FORBIDDEN)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.FORBIDDEN.getStatusCode()))
                .build());
    DISPATCH.put(
        NotFoundException.class,
        e ->
            Response.status(Response.Status.NOT_FOUND)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.NOT_FOUND.getStatusCode()))
                .build());
    DISPATCH.put(
        UnknownIdentifierException.class,
        e ->
            Response.status(Response.Status.NOT_FOUND)
                .type(MediaType.APPLICATION_JSON)
                .entity(new Error(e.getMessage(), Response.Status.NOT_FOUND.getStatusCode()))
                .build());
    DISPATCH.put(
        UnableToExecuteStatementException.class, Resource::unableToExecuteExceptionHandler);
    DISPATCH.put(PSQLException.class, Resource::unableToExecuteExceptionHandler);
    DISPATCH.put(
        SQLSyntaxErrorException.class,
        e ->
            errorLoggedExceptionHandler(
                e,
                new Error(
                    "Database Error", Response.Status.INTERNAL_SERVER_ERROR.getStatusCode())));
    DISPATCH.put(
        SQLException.class,
        e ->
            errorLoggedExceptionHandler(
                e,
                new Error(
                    "Database Error", Response.Status.INTERNAL_SERVER_ERROR.getStatusCode())));
    DISPATCH.put(
        Exception.class,
        e ->
            errorLoggedExceptionHandler(
                e,
                new Error(
                    Response.Status.INTERNAL_SERVER_ERROR.getReasonPhrase(),
                    Response.Status.INTERNAL_SERVER_ERROR.getStatusCode())));
  }

  private static Response errorLoggedExceptionHandler(Exception e, Error error) {
    LoggerFactory.getLogger(Resource.class.getName()).error(e.getMessage());
    // static makes using the interface less flexible
    Sentry.captureEvent(new SentryEvent(e));
    return Response.serverError().type(MediaType.APPLICATION_JSON).entity(error).build();
  }

  // Helper method to process generic JDBI Postgres exceptions for responses
  protected static Response unableToExecuteExceptionHandler(Exception e) {
    // default status definition
    LoggerFactory.getLogger(Resource.class.getName()).error(e.getMessage());
    // static makes using the interface less flexible
    Sentry.captureEvent(new SentryEvent(e));

    var status = vendorCodeStatusMap.get(PSQLState.UNKNOWN_STATE.getState());

    try {
      if (e.getCause() instanceof PSQLException) {
        String vendorCode = ((PSQLException) e.getCause()).getSQLState();
        if (vendorCodeStatusMap.containsKey(vendorCode)) {
          status = vendorCodeStatusMap.get(vendorCode);
        }
      }
    } catch (Exception error) {
      // no need to handle, default status already assigned
    }

    int statusCode = status.getLeft();
    String message = status.getRight();

    return Response.status(statusCode)
        .type(MediaType.APPLICATION_JSON)
        .entity(new Error(message, statusCode))
        .build();
  }

  protected Response createExceptionResponse(Exception e) {
    try {
      logWarn("Returning error response to client: " + e.getMessage());
      ExceptionHandler handler = DISPATCH.get(e.getClass());
      if (handler != null) {
        return handler.handle(e);
      } else {
        return internalServerError(e);
      }
    } catch (Throwable t) {
      logThrowable(t);
      return internalServerError(e);
    }
  }

  /**
   * Answers an exception no handler maps with a generic 500. The exception's message can hold
   * internal detail, such as a host or a query, so it goes only to the log, under a reference the
   * body also carries for support to find it.
   */
  private Response internalServerError(Exception e) {
    String reference = UUID.randomUUID().toString();
    logException("Internal server error, reference %s:".formatted(reference), e);
    return Response.serverError()
        .type(MediaType.APPLICATION_JSON)
        .entity(
            new Error(
                "Internal server error (reference %s)".formatted(reference),
                Response.Status.INTERNAL_SERVER_ERROR.getStatusCode()))
        .build();
  }

  /** An integer query parameter, or {@code absent} when it is not given. */
  protected static int parseIntParam(String name, String value, int absent) {
    if (value == null) {
      return absent;
    }
    try {
      return Integer.parseInt(value);
    } catch (NumberFormatException e) {
      throw new BadRequestException(name + " must be an integer", e);
    }
  }

  StreamingOutput createStreamingOutput(InputStream inputStream) {
    return output -> {
      try {
        output.write(IOUtils.toByteArray(inputStream));
      } catch (Exception e) {
        logException(e);
        throw e;
      }
    };
  }

  /** Refuses what isn't strict JSON, such as single quotes, which the shared instance accepts. */
  private static final Gson STRICT_GSON =
      GsonUtil.getInstance().newBuilder().setStrictness(Strictness.STRICT).create();

  /**
   * Reads the submission a signing official's approval names. An approval must name it: no body or
   * {} is a 400.
   */
  protected SubmissionApproval readSubmissionApproval(String body) {
    return readSubmissionApproval(body, null);
  }

  /**
   * Reads the submission an approval names when the path names its DAR, so the body may give only
   * the submission date.
   *
   * @param pathReferenceId The DAR the path names; null when the body must name it
   */
  protected SubmissionApproval readSubmissionApproval(String body, String pathReferenceId) {
    String unnamed =
        pathReferenceId == null
            ? "Name the approved submission with its referenceId and submissionDate"
            : "Name the approved submission with its submissionDate";
    if (body == null || body.isBlank()) {
      throw new BadRequestException(unnamed);
    }
    // A JSON null fails here: it isn't an object. A body of only a byte order mark reads as null.
    JsonObject fields = STRICT_GSON.fromJson(body, JsonObject.class);
    if (fields == null || fields.isEmpty()) {
      throw new BadRequestException(unnamed);
    }
    // An unknown or misspelled key is refused rather than ignored.
    if (!Set.of("referenceId", "submissionDate").containsAll(fields.keySet())) {
      throw new BadRequestException("Only referenceId and submissionDate name the submission");
    }
    // Read from the text: a parsed tree would truncate a fractional or overflowing date.
    SubmissionApproval approval = STRICT_GSON.fromJson(body, SubmissionApproval.class);
    String referenceId = approval.referenceId() == null ? pathReferenceId : approval.referenceId();
    if (approval.submissionDate() == null || referenceId == null) {
      throw new BadRequestException(unnamed);
    }
    return new SubmissionApproval(referenceId, approval.submissionDate());
  }

  protected void validateFileDetails(ContentDisposition contentDisposition) {
    FileValidator validator = new FileValidator();
    boolean validName =
        validator.isValidFileName(
            "validating uploaded file name", contentDisposition.getFileName(), true);
    if (!validName) {
      throw new IllegalArgumentException("File name is invalid");
    }
    // Size is checked as the upload streams to storage (GCSService.storeDocument): browsers don't
    // declare it.
  }

  /**
   * Validate that the current authenticated user can access this resource. If the user has one of
   * the provided roles, then access is allowed. If not, then the authenticated user must have the
   * same identity as the `userId` parameter they are requesting information for.
   *
   * <p>Typically, we use this to ensure that a non-privileged user is the creator of an entity. In
   * those cases, pass in an empty list of privileged roles.
   *
   * <p>Privileged users such as admins, chairpersons, and members, may be allowed access to some
   * resources even if they are not the creator/owner.
   *
   * @param privilegedRoles List of privileged UserRoles enums
   * @param authedUser The authenticated User
   * @param userId The user id that the authenticated user is requesting access for
   */
  void validateAuthedRoleUser(
      final List<UserRoles> privilegedRoles, final User authedUser, final Integer userId) {
    // Through User rather than over getRoles() directly: a user with no user_role rows has a null
    // role list, not an empty one, and streaming it threw a NullPointerException that Jersey turned
    // into a 500 where a plain denial was meant. hasAnyUserRole matches on the same role ids.
    boolean authedUserHasRole = authedUser.hasAnyUserRole(privilegedRoles);
    if (!authedUserHasRole && !authedUser.getUserId().equals(userId)) {
      throw new ForbiddenException("User does not have permission");
    }
  }

  /**
   * Validate that the user has the actual role name provided. This is useful for determining when a
   * user hits an endpoint that is permitted to multiple different roles and is requesting a
   * role-specific view of a data entity.
   *
   * <p>In these cases, we need to make sure that the role name provided is a real one and that the
   * user actually has that role to prevent escalated privilege violations.
   *
   * @param user The User
   * @param roleName The UserRole name
   * @return the user's role
   */
  UserRoles validateUserHasRoleName(User user, String roleName) {
    UserRoles thisRole = UserRoles.getUserRoleFromName(roleName);
    if (thisRole == null || !user.hasUserRole(thisRole)) {
      throw new BadRequestException("Invalid role selection: " + roleName);
    }
    return thisRole;
  }

  /**
   * Unmarshal/serialize an object using `Gson`. In general, we should prefer Gson over Jackson for
   * ease of use and the need for far less boilerplate code.
   *
   * @param o The object to unmarshal
   * @return String version of the object
   */
  protected String unmarshal(Object o) {
    return GsonUtil.buildGson().toJson(o);
  }

  /**
   * Finds and validates all the files uploaded to the multipart.
   *
   * @param multipart Form data
   * @return Map of file body parts, where the key is the name of the field and the value is the
   *     body part including the file(s).
   */
  protected Map<String, FormDataBodyPart> extractFilesFromMultiPart(FormDataMultiPart multipart) {
    if (Objects.isNull(multipart)) {
      return Map.of();
    }

    Map<String, FormDataBodyPart> files = new HashMap<>();
    for (List<FormDataBodyPart> parts : multipart.getFields().values()) {
      for (FormDataBodyPart part : parts) {
        if (Objects.nonNull(part.getContentDisposition().getFileName())) {
          validateFileDetails(part.getContentDisposition());
          files.put(part.getName(), part);
        }
      }
    }

    return files;
  }

  private interface ExceptionHandler {

    Response handle(Exception e);
  }
}
