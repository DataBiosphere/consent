package org.broadinstitute.consent.http.resources;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.fail;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.ForbiddenException;
import java.util.List;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.models.User;
import org.glassfish.jersey.media.multipart.FormDataContentDisposition;
import org.jdbi.v3.core.statement.StatementContext;
import org.jdbi.v3.core.statement.StatementExceptions;
import org.jdbi.v3.core.statement.UnableToExecuteStatementException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.postgresql.util.PSQLException;
import org.postgresql.util.PSQLState;

@ExtendWith(MockitoExtension.class)
class ResourceTest {

  @Test
  void testUnableToExecuteExceptionGeneric() {
    var error = new UnableToExecuteStatementException("generic error");
    var result = Resource.unableToExecuteExceptionHandler(error);
    var entity = (Error) result.getEntity();
    assertThat(result.getStatus(), is(500));
    assertThat(entity.message(), is("Database error"));
  }

  /**
   * An exception no handler maps returns a generic 500. Its message, which can name internal hosts,
   * stays in the log, and the body carries a reference to find it there.
   */
  @Test
  void anUnmappedExceptionReturnsAGenericServerError() {
    Resource resource = new Resource() {};
    var internal = new IllegalStateException("host [https://cluster.example.es.io:443] said no");

    var result = resource.createExceptionResponse(internal);

    assertThat(result.getStatus(), is(500));
    var message = ((Error) result.getEntity()).message();
    assertThat(
        message,
        matchesPattern(
            "Internal server error \\(reference [0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}\\)"));
    assertThat(message, not(containsString("cluster.example.es.io")));
  }

  /** A subclass of a mapped exception is not mapped, so it also gets the generic 500. */
  @Test
  void anUnmappedSubclassOfAMappedExceptionReturnsAGenericServerError() {
    Resource resource = new Resource() {};
    var internal = new java.io.FileNotFoundException("/etc/consent/secret.yaml");

    var result = resource.createExceptionResponse(internal);

    assertThat(result.getStatus(), is(500));
    assertThat(((Error) result.getEntity()).message(), not(containsString("secret.yaml")));
  }

  @Test
  void testUnableToExecuteExceptionDatabaseConflict() {
    PSQLException psqlException =
        new PSQLException(
            "duplicate key value violates unique constraint", PSQLState.UNIQUE_VIOLATION);
    StatementContext ctx = mock(StatementContext.class);
    StatementExceptions exceptions = mock(StatementExceptions.class);
    when(ctx.getConfig(StatementExceptions.class)).thenReturn(exceptions);
    UnableToExecuteStatementException exception =
        new UnableToExecuteStatementException("Failed to execute statement", psqlException, ctx);

    var result = Resource.unableToExecuteExceptionHandler(exception);
    var entity = (Error) result.getEntity();
    assertThat(result.getStatus(), is(409));
    assertThat(entity.message(), is("Database conflict"));
  }

  @Test
  void testUnableToExecuteExceptionDeadlockIsAConflict() {
    PSQLState psqlState = mock(PSQLState.class);
    when(psqlState.getState()).thenReturn("40P01");
    PSQLException psqlException = new PSQLException("deadlock detected", psqlState);
    StatementContext ctx = mock(StatementContext.class);
    StatementExceptions exceptions = mock(StatementExceptions.class);
    when(ctx.getConfig(StatementExceptions.class)).thenReturn(exceptions);
    UnableToExecuteStatementException exception =
        new UnableToExecuteStatementException("Failed to execute statement", psqlException, ctx);

    var result = Resource.unableToExecuteExceptionHandler(exception);
    var entity = (Error) result.getEntity();
    assertThat(result.getStatus(), is(409));
    assertThat(entity.message(), is("Another change held the same data. Try again."));
  }

  @Test
  void testUnableToExecuteExceptionInvalidByteSequence() {
    PSQLState psqlState = mock(PSQLState.class);
    // PSQLState is missing the enum constant 22021 for invalid byte sequence but returns it so we
    // mock it
    when(psqlState.getState()).thenReturn("22021");
    PSQLException psqlException =
        new PSQLException("invalid byte sequence for encoding \"UTF8\": 0x00", psqlState);
    StatementContext ctx = mock(StatementContext.class);
    StatementExceptions exceptions = mock(StatementExceptions.class);
    when(ctx.getConfig(StatementExceptions.class)).thenReturn(exceptions);
    UnableToExecuteStatementException exception =
        new UnableToExecuteStatementException("Failed to execute statement", psqlException, ctx);

    var result = Resource.unableToExecuteExceptionHandler(exception);
    var entity = (Error) result.getEntity();
    assertThat(result.getStatus(), is(400));
    assertThat(entity.message(), is("Invalid byte sequence"));
  }

  @Test
  void testValidateFileDetails() {
    Resource abstractResource = mock(Resource.class, Mockito.CALLS_REAL_METHODS);
    FormDataContentDisposition fileDetail = mock(FormDataContentDisposition.class);
    when(fileDetail.getFileName()).thenReturn("temp.txt");
    try {
      abstractResource.validateFileDetails(fileDetail);
    } catch (Exception e) {
      fail(e.getMessage());
    }
  }

  @Test
  void testValidateFileDetailsFileName() {
    Resource abstractResource = mock(Resource.class, Mockito.CALLS_REAL_METHODS);
    FormDataContentDisposition fileDetail = mock(FormDataContentDisposition.class);
    when(fileDetail.getFileName()).thenReturn("C:\\temp\\virus.exe");
    assertThrows(
        IllegalArgumentException.class,
        () -> {
          abstractResource.validateFileDetails(fileDetail);
        });
  }

  /**
   * A user with no user_role rows has a null role list, not an empty one. Streaming it threw a
   * NullPointerException, which Jersey renders as a 500 where the caller should simply have been
   * denied. The same shape was fixed in AuthorizationHelper; this is the other site.
   */
  @Test
  void testValidateAuthedRoleUserDeniesAUserWhoseRolesAreNull() {
    User noRoles = new User();
    noRoles.setUserId(1);
    assertNull(noRoles.getRoles(), "the case under test is a null role list, not an empty one");

    Resource resource = new Resource() {};
    List<UserRoles> privileged = List.of(UserRoles.ADMIN);

    assertThrows(
        ForbiddenException.class, () -> resource.validateAuthedRoleUser(privileged, noRoles, 2));
  }

  /** The same caller asking about themselves is allowed through without consulting roles. */
  @Test
  void testValidateAuthedRoleUserAllowsSelfWhenRolesAreNull() {
    User noRoles = new User();
    noRoles.setUserId(1);

    Resource resource = new Resource() {};
    List<UserRoles> privileged = List.of(UserRoles.ADMIN);

    assertDoesNotThrow(() -> resource.validateAuthedRoleUser(privileged, noRoles, 1));
  }
}
