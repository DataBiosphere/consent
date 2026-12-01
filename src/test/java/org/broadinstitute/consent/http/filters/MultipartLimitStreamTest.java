package org.broadinstitute.consent.http.filters;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.broadinstitute.consent.http.exceptions.RequestTooLargeException;
import org.junit.jupiter.api.Test;

class MultipartLimitStreamTest {

  private static final String BOUNDARY = "b0undary";

  private static final MultipartLimits LIMITS = new MultipartLimits(3, 128, 1024 * 1024, 8);

  @Test
  void testAMultipartBodyWithinTheLimitsIsReadWhole() throws IOException {
    byte[] body =
        multipart(
            part("form-data; name=\"dataset\"", "{}"),
            part("form-data; name=\"file\"; filename=\"a.pdf\"", "a file longer than a field"));

    assertArrayEquals(body, multipartStream(body).readAllBytes());
  }

  @Test
  void testSkippedBytesAreScannedAndMarksAreRefused() throws IOException {
    InputStream stream =
        multipartStream(multipart(part("", ""), part("", ""), part("", ""), part("", "")));

    assertFalse(stream.markSupported());
    assertThrows(IOException.class, stream::reset);
    assertThrows(RequestTooLargeException.class, () -> stream.skip(1000));
  }

  @Test
  void testABodyThatEndsBeforeItsClosingBoundaryIsRefused() {
    for (String body :
        new String[] {
          "--" + BOUNDARY + "\r\nContent-Disposition: form-data; name=\"p\"\n--" + BOUNDARY + "\n",
          "--" + BOUNDARY + "\r\n\r\nno closing boundary",
          "no boundary at all"
        }) {
      InputStream stream = multipartStream(body.getBytes(StandardCharsets.ISO_8859_1));

      RequestTooLargeException e =
          assertThrows(RequestTooLargeException.class, stream::readAllBytes, body);
      assertTrue(e.getMessage().contains("closing"), e::getMessage);
    }
  }

  @Test
  void testTooManyPartsAreRefused() {
    byte[] body = multipart(part("", ""), part("", ""), part("", ""), part("", ""));

    assertRefused(body, "parts");
  }

  @Test
  void testPartsAreCountedWhenTheBoundaryArrivesAByteAtATime() {
    InputStream stream =
        multipartStream(multipart(part("", ""), part("", ""), part("", ""), part("", "")));

    RequestTooLargeException e =
        assertThrows(
            RequestTooLargeException.class,
            () -> {
              while (stream.read() != -1) {
                // Read one byte at a time.
              }
            });
    assertTrue(e.getMessage().contains("parts"));
  }

  @Test
  void testTheLimitOfPartsIsAllowed() throws IOException {
    byte[] body = multipart(part("", ""), part("", ""), part("", ""));

    assertArrayEquals(body, multipartStream(body).readAllBytes());
  }

  @Test
  void testPartsAreCountedEvenWithoutCrlfFraming() {
    String body = ("--" + BOUNDARY + "\n\n").repeat(5);

    assertRefused(body.getBytes(StandardCharsets.ISO_8859_1), "parts");
  }

  @Test
  void testHeadersMayEndWithBareLineFeeds() throws IOException {
    String body =
        "--"
            + BOUNDARY
            + "\nContent-Disposition: form-data; name=\"file\"\n\n"
            + "x".repeat(512)
            + "\n--"
            + BOUNDARY
            + "--\n";

    byte[] bytes = body.getBytes(StandardCharsets.ISO_8859_1);
    assertArrayEquals(bytes, multipartStream(bytes).readAllBytes());
  }

  @Test
  void testABoundaryInsideHeadersDoesNotResetTheirLimit() {
    String headers = ("X-Padding: --" + BOUNDARY + "\r\n").repeat(20);
    byte[] body =
        ("--" + BOUNDARY + "\r\n" + headers + "\r\n\r\n--" + BOUNDARY + "--\r\n").getBytes();

    RequestTooLargeException e =
        assertThrows(
            RequestTooLargeException.class,
            new MultipartLimitStream(
                    new ByteArrayInputStream(body),
                    new MultipartLimits(100, 128, 1024 * 1024, 8),
                    BOUNDARY,
                    Set.of())
                ::readAllBytes);
    assertTrue(e.getMessage().contains("headers"), e::getMessage);
  }

  @Test
  void testAFieldAtTheLimitIsAllowed() throws IOException {
    byte[] body = multipart(part("form-data; name=\"dataset\"", "01234567"));

    assertArrayEquals(body, multipartStream(body).readAllBytes());
  }

  @Test
  void testABoundaryMidLineDoesNotEndAField() {
    byte[] body =
        multipart(part("form-data; name=\"dataset\"", "x--" + BOUNDARY + "\r\n\r\n0123456789"));

    assertRefused(body, "fields");
  }

  @Test
  void testABoundaryFollowedByTextDoesNotEndAField() {
    byte[] body =
        multipart(
            part("form-data; name=\"dataset\"", "\r\n--" + BOUNDARY + "zz\r\n\r\n0123456789"));

    assertRefused(body, "fields");
  }

  @Test
  void testASingleHyphenAfterABoundaryDoesNotEndAField() {
    byte[] body =
        multipart(part("form-data; name=\"dataset\"", "\r\n--" + BOUNDARY + "-\n\r\n0123456789"));

    assertRefused(body, "fields");
  }

  @Test
  void testAFieldAtTheLimitEndsAtARealBoundary() throws IOException {
    byte[] body =
        multipart(
            part("form-data; name=\"dataset\"", "01234567"),
            part("form-data; name=\"file\"; filename=\"a.pdf\"", "0123456789"));

    assertArrayEquals(body, multipartStream(body).readAllBytes());
  }

  @Test
  void testABoundaryThatDidNotEndAFieldIsCountedOnce() throws IOException {
    byte[] body = multipart(part("form-data; name=\"dataset\"", "--" + BOUNDARY + "X12345"));
    InputStream stream =
        new MultipartLimitStream(
            new ByteArrayInputStream(body),
            new MultipartLimits(3, 128, 1024 * 1024, 16),
            BOUNDARY,
            Set.of("dataset"));

    assertArrayEquals(body, stream.readAllBytes());
  }

  @Test
  void testABoundaryMidLineInAFileDoesNotStartAPart() throws IOException {
    byte[] body =
        multipart(
            part(
                "form-data; name=\"file\"; filename=\"a.pdf\"",
                "x--" + BOUNDARY + "A".repeat(200)));

    assertArrayEquals(body, multipartStream(body).readAllBytes());
  }

  @Test
  void testBoundariesMidLineCountTowardTheParts() {
    byte[] body =
        multipart(
            part("form-data; name=\"file\"; filename=\"a.pdf\"", ("x--" + BOUNDARY).repeat(4)));

    assertRefused(body, "parts");
  }

  @Test
  void testLongPaddingAfterABoundaryIsRefused() {
    String padded = "--" + BOUNDARY + " ".repeat(1001) + "\r\n\r\n";

    assertRefused(padded.getBytes(StandardCharsets.ISO_8859_1), "spaces");
  }

  @Test
  void testLongPaddingAfterABoundaryInAFieldIsRefused() {
    byte[] body =
        multipart(
            part("form-data; name=\"dataset\"", "--" + BOUNDARY + "\t".repeat(1001) + "\r\n"));

    assertRefused(body, "spaces");
  }

  @Test
  void testALineThatIsNotABoundaryDoesNotStartHeaders() {
    String body =
        "--"
            + BOUNDARY
            + "xx\r\n--"
            + BOUNDARY
            + "\r\n Content-Disposition: form-data; name=\"dataset\"\r\n\r\n0123456789\r\n--"
            + BOUNDARY
            + "--\r\n";

    assertRefused(body.getBytes(StandardCharsets.ISO_8859_1), "fields");
  }

  @Test
  void testAFieldAfterARejectedFirstBoundaryIsFound() {
    String body =
        "--"
            + BOUNDARY
            + "x\r\n\r\nzz--"
            + BOUNDARY
            + "\r\nContent-Disposition: form-data; name=\"dataset\"\r\n\r\n0123456789\r\n--"
            + BOUNDARY
            + "--\r\n";

    assertRefused(body.getBytes(StandardCharsets.ISO_8859_1), "fields");
  }

  @Test
  void testAFoldedFileDispositionIsNotTakenForAField() throws IOException {
    String headers =
        "\r\nContent-Disposition: form-data;\r\n\tname=\"file\"; filename=\"a.pdf\"\r\n\r\n";
    byte[] body =
        ("--" + BOUNDARY + headers + "0123456789" + "\r\n--" + BOUNDARY + "--\r\n").getBytes();

    assertArrayEquals(body, multipartStream(body).readAllBytes());
  }

  @Test
  void testARealBoundaryEndsAField() throws IOException {
    byte[] body =
        multipart(
            part("form-data; name=\"dataset\"", "{}"),
            part("form-data; name=\"file\"; filename=\"a.pdf\"", "0123456789"));

    assertArrayEquals(body, multipartStream(body).readAllBytes());
  }

  @Test
  void testTheMostPaddingAfterABoundaryIsAllowed() throws IOException {
    String body = "--" + BOUNDARY + " ".repeat(1000) + "\r\n\r\n\r\n--" + BOUNDARY + "--\r\n";
    byte[] bytes = body.getBytes(StandardCharsets.ISO_8859_1);

    assertArrayEquals(bytes, multipartStream(bytes).readAllBytes());
  }

  @Test
  void testTheEpilogueIsNotScanned() throws IOException {
    String epilogue = "--" + BOUNDARY + " ".repeat(1001) + "\r\n" + "x".repeat(200);
    byte[] body =
        (new String(multipart(part("", "")), StandardCharsets.ISO_8859_1) + epilogue)
            .getBytes(StandardCharsets.ISO_8859_1);

    assertArrayEquals(body, multipartStream(body).readAllBytes());
  }

  @Test
  void testAClosingBoundaryInThePreambleDoesNotStartAPart() {
    String body =
        "--"
            + BOUNDARY
            + "--\r\n\r\nzz--"
            + BOUNDARY
            + "\r\nContent-Disposition: form-data; name=\"dataset\"\r\n\r\n0123456789\r\n--"
            + BOUNDARY
            + "--\r\n";

    assertRefused(body.getBytes(StandardCharsets.ISO_8859_1), "fields");
  }

  @Test
  void testABoundaryInsideARejectedOneInThePreambleStartsAPart() {
    InputStream stream =
        new MultipartLimitStream(
            new ByteArrayInputStream(
                ("----\r\nX-Padding: " + "x".repeat(200) + "\r\n\r\n\r\n---")
                    .getBytes(StandardCharsets.ISO_8859_1)),
            LIMITS,
            "-",
            Set.of("dataset"));

    RequestTooLargeException e = assertThrows(RequestTooLargeException.class, stream::readAllBytes);
    assertTrue(e.getMessage().contains("headers"), e::getMessage);
  }

  @Test
  void testTheHeadersOfAllPartsAreBoundedTogether() {
    String part = "--" + BOUNDARY + "\r\nX-Padding: " + "x".repeat(16000) + "\r\n\r\n\r\n";
    byte[] body =
        (part.repeat(70) + "--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.ISO_8859_1);
    InputStream stream =
        new MultipartLimitStream(
            new ByteArrayInputStream(body),
            new MultipartLimits(1000, 16384, 1024 * 1024, 1024),
            BOUNDARY,
            Set.of());

    RequestTooLargeException e = assertThrows(RequestTooLargeException.class, stream::readAllBytes);
    assertTrue(e.getMessage().contains("total"), e::getMessage);
  }

  @Test
  void testAFieldAfterARejectedClosingInThePreambleIsFound() {
    String body =
        "--B--B\r\nContent-Disposition: form-data; name=\"dataset\"\r\n\r\n0123456789\r\n--B--\r\n";
    InputStream stream =
        new MultipartLimitStream(
            new ByteArrayInputStream(body.getBytes(StandardCharsets.ISO_8859_1)),
            LIMITS,
            "B",
            Set.of("dataset"));

    RequestTooLargeException e = assertThrows(RequestTooLargeException.class, stream::readAllBytes);
    assertTrue(e.getMessage().contains("fields"), e::getMessage);
  }

  @Test
  void testAnOversizeHeaderBlockIsRefused() {
    byte[] body =
        multipart(part("form-data; name=\"file\"; filename=\"" + "x".repeat(200) + "\"", ""));

    assertRefused(body, "headers");
  }

  @Test
  void testAnOversizeFieldIsRefused() {
    byte[] body = multipart(part("form-data; name=\"dataset\"", "0123456789"));

    assertRefused(body, "fields");
  }

  @Test
  void testAFieldIsRefusedEvenWhenItClaimsAFileName() {
    byte[] body = multipart(part("form-data; name=\"dataset\"; filename=\"d.json\"", "0123456789"));

    assertRefused(body, "fields");
  }

  @Test
  void testAFieldIsFoundWhateverTheHeaderCaseAndFolding() {
    String headers =
        "\r\ncontent-disposition: form-data;\r\n name=\"dataset\"\r\n\r\n" + "0123456789" + "\r\n";
    byte[] body = ("--" + BOUNDARY + headers + "--" + BOUNDARY + "--\r\n").getBytes();

    assertRefused(body, "fields");
  }

  @Test
  void testAPartWhoseDispositionCannotBeParsedIsTreatedAsAField() {
    byte[] body = multipart(part("form-data; name=\"unterminated", "0123456789"));

    assertRefused(body, "fields");
  }

  private static void assertRefused(byte[] body, String limit) {
    RequestTooLargeException e =
        assertThrows(RequestTooLargeException.class, multipartStream(body)::readAllBytes);
    assertTrue(e.getMessage().contains(limit), e::getMessage);
  }

  private static String part(String disposition, String content) {
    String headers = disposition.isEmpty() ? "" : "\r\nContent-Disposition: " + disposition;
    return "--" + BOUNDARY + headers + "\r\n\r\n" + content + "\r\n";
  }

  private static byte[] multipart(String... parts) {
    return (String.join("", parts) + "--" + BOUNDARY + "--\r\n")
        .getBytes(StandardCharsets.ISO_8859_1);
  }

  private static InputStream multipartStream(byte[] body) {
    return new MultipartLimitStream(
        new ByteArrayInputStream(body), LIMITS, BOUNDARY, Set.of("dataset"));
  }
}
