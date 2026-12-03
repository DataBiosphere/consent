package org.broadinstitute.consent.http.exceptions;

import java.io.IOException;

/** A request body took longer to arrive than its limit allows. Answered with a 408. */
public class RequestTimeoutException extends IOException {
  public RequestTimeoutException(String message) {
    super(message);
  }
}
