package org.broadinstitute.consent.http.filters;

import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.container.ContainerRequestContext;
import jakarta.ws.rs.container.ContainerRequestFilter;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.InputStream;
import java.math.BigDecimal;
import java.util.Set;
import java.util.regex.Pattern;
import org.broadinstitute.consent.http.mappers.TemplateTooLargeExceptionMapper;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.util.ContentLength;

/**
 * Bounds an upload request before Jersey reads it. A multipart body is written to temporary disk as
 * Jersey parses it, before the resource method runs, so the per-file limit applied while a file
 * streams to storage comes too late to protect the disk.
 *
 * <p>Two guards, as for templates ({@link TemplateSizeLimitFilter}): a {@code Content-Length} past
 * the limit is refused before a byte is read, and the entity stream is bounded, so a chunked body,
 * or one whose length understates it, stops at the limit. Either way the client gets a 413, from
 * {@code RequestTooLargeExceptionMapper} when the read was stopped. A multipart body is also held
 * to {@link MultipartLimits} as it is read.
 */
public class UploadSizeLimitFilter implements ContainerRequestFilter {

  private static final Pattern VALID_BOUNDARY =
      Pattern.compile("[0-9A-Za-z'()+_,\\-./:=? ]{0,69}[0-9A-Za-z'()+_,\\-./:=?]");

  private final long maxBytes;
  private final MultipartLimits multipartLimits;
  private final Set<String> fieldNames;
  private final String message;

  UploadSizeLimitFilter(long maxBytes) {
    this(maxBytes, MultipartLimits.DEFAULT, Set.of());
  }

  UploadSizeLimitFilter(long maxBytes, MultipartLimits multipartLimits, Set<String> fieldNames) {
    this.maxBytes = maxBytes;
    this.multipartLimits = multipartLimits;
    this.fieldNames = fieldNames;
    this.message =
        "Request is too large. Max size is: %s MB"
            .formatted(BigDecimal.valueOf(maxBytes, 6).stripTrailingZeros().toPlainString());
  }

  long maxBytes() {
    return maxBytes;
  }

  @Override
  public void filter(ContainerRequestContext requestContext) {
    if (ContentLength.declared(requestContext.getHeaderString(HttpHeaders.CONTENT_LENGTH))
        > maxBytes) {
      requestContext.abortWith(TemplateTooLargeExceptionMapper.tooLarge(message));
      return;
    }
    String boundary;
    try {
      boundary = boundary(requestContext.getMediaType());
    } catch (BadRequestException e) {
      requestContext.abortWith(badBoundary(e));
      return;
    }
    InputStream bounded =
        new BoundedEntityStream(requestContext.getEntityStream(), maxBytes, message);
    requestContext.setEntityStream(
        boundary == null
            ? bounded
            : new MultipartLimitStream(bounded, multipartLimits, boundary, fieldNames));
  }

  static Response badBoundary(BadRequestException e) {
    return Response.status(Response.Status.BAD_REQUEST)
        .type(MediaType.APPLICATION_JSON)
        .entity(new Error(e.getMessage(), Response.Status.BAD_REQUEST.getStatusCode()))
        .build();
  }

  /**
   * The boundary of a multipart body as the multipart reader will use it, unquoted the same way, or
   * null for any other body. A boundary outside RFC 2046 is refused rather than guessed at.
   */
  static String boundary(MediaType mediaType) {
    if (mediaType == null || !"multipart".equalsIgnoreCase(mediaType.getType())) {
      return null;
    }
    String boundary = mediaType.getParameters().get("boundary");
    if (boundary != null && boundary.startsWith("\"")) {
      boolean quoted = boundary.length() >= 2 && boundary.endsWith("\"");
      boundary = quoted ? boundary.substring(1, boundary.length() - 1) : null;
    }
    if (boundary == null || !VALID_BOUNDARY.matcher(boundary).matches()) {
      throw new BadRequestException("The multipart boundary is missing or invalid");
    }
    return boundary;
  }
}
