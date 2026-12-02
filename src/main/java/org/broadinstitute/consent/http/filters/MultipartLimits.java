package org.broadinstitute.consent.http.filters;

/**
 * What the parts of one multipart upload may hold. Mimepull costs heap per part and per header byte
 * far beyond their size on the wire, and Jersey reads a form field bound to a value whole, so these
 * are bounded as well as the request's bytes.
 */
record MultipartLimits(
    int maxParts, int maxPartHeaderBytes, int maxHeaderBytes, long maxFieldBytes) {

  static final MultipartLimits DEFAULT =
      new MultipartLimits(1000, 16 * 1024, 1024 * 1024, 16L * 1024 * 1024);
}
