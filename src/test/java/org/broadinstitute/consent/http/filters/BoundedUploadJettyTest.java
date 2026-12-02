package org.broadinstitute.consent.http.filters;

import static org.junit.jupiter.api.Assertions.assertEquals;

import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.mappers.RequestTooLargeExceptionMapper;
import org.broadinstitute.consent.http.service.studytemplate.StudyTemplateValidationService;
import org.broadinstitute.consent.http.util.gson.JerseyGsonProvider;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.glassfish.jersey.media.multipart.FormDataMultiPart;
import org.glassfish.jersey.media.multipart.FormDataParam;
import org.glassfish.jersey.media.multipart.MultiPartFeature;
import org.glassfish.jersey.media.multipart.MultiPartProperties;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.servlet.ServletContainer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Sends oversized bodies chunked to a real server, which the in-memory test container can't do (it
 * always declares the length): only then does the bound on the stream, rather than the check on the
 * declared length, have to stop the read. Checks the answer is a 413 and that nothing the refused
 * read wrote to temporary disk is left behind.
 */
class BoundedUploadJettyTest {

  @Path("/")
  public static class UploadResource {

    @POST
    @Path("template")
    @TemplateSizeLimited
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public Response template(FormDataMultiPart multipart) throws IOException {
      // The template resource's parameter: the whole message, not one part.
      InputStream file = multipart.getField("file").getValueAs(InputStream.class);
      return Response.ok(Long.toString(file.transferTo(java.io.OutputStream.nullOutputStream())))
          .build();
    }

    // Answers with what is in the temporary directory while the parsed body is still held.
    @POST
    @Path("spilled")
    @TemplateSizeLimited
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public Response spilled(@FormDataParam("file") InputStream file) {
      return Response.ok(Integer.toString(temporaryFiles().size())).build();
    }

    @POST
    @Path("upload")
    @UploadSizeLimited
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public Response upload(@FormDataParam("file") InputStream file) throws IOException {
      return Response.ok(Long.toString(file.transferTo(java.io.OutputStream.nullOutputStream())))
          .build();
    }

    @POST
    @Path("field")
    @UploadSizeLimited(maxBytes = 20_000_000)
    @Consumes(MediaType.MULTIPART_FORM_DATA)
    public Response field(
        @FormDataParam("dataset") String dataset, @FormDataParam("file") InputStream file)
        throws IOException {
      long fileBytes = file.transferTo(java.io.OutputStream.nullOutputStream());
      return Response.ok(dataset.length() + "," + fileBytes).build();
    }

    @POST
    @Path("binary")
    @UploadSizeLimited
    @Consumes("application/binary")
    public Response binary(byte[] body) {
      return Response.ok(Integer.toString(body.length)).build();
    }

    // A JSON body read whole into a String, as the support request routes read theirs.
    @POST
    @Path("json")
    @UploadSizeLimited(maxBytes = JSON_LIMIT)
    @Consumes(MediaType.APPLICATION_JSON)
    public Response json(String body) {
      return Response.ok(Integer.toString(body.length())).build();
    }
  }

  private static final long UPLOAD_LIMIT = 100_000;
  private static final long JSON_LIMIT = 64_000;

  @TempDir private static java.nio.file.Path tempDir;
  private static Server server;
  private static String base;

  @BeforeAll
  static void start() throws Exception {
    ResourceConfig config =
        new ResourceConfig()
            .register(new UploadResource())
            .register(TemplateSizeLimitFilter.class)
            .register(RequestTooLargeExceptionMapper.class)
            .register(JerseyGsonProvider.class)
            .register(new UploadSizeLimitFeature(UPLOAD_LIMIT))
            .register(MultiPartFeature.class)
            .register(new MultiPartProperties().tempDir(tempDir.toString()).resolver());
    server = new Server(0);
    ServletContextHandler context = new ServletContextHandler();
    context.addServlet(new ServletHolder(new ServletContainer(config)), "/*");
    server.setHandler(context);
    server.start();
    base = "http://localhost:" + ((ServerConnector) server.getConnectors()[0]).getLocalPort();
  }

  @AfterAll
  static void stop() throws Exception {
    server.stop();
  }

  @Test
  void testATemplateSentChunkedPastTheCapIsRefusedAndLeavesNoTemporaryFile() throws Exception {
    HttpResponse<String> response =
        sendChunked("template", multipart((int) TemplateSizeLimitFilter.MAX_REQUEST_BYTES + 1));

    assertEquals(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), response.statusCode());
    assertEquals(
        "{\"message\":\"" + StudyTemplateValidationService.TOO_LARGE_MESSAGE + "\",\"code\":413}",
        response.body());
    assertEquals(List.of(), temporaryFiles());
  }

  @Test
  void testATemplateWithinTheCapIsRead() throws Exception {
    HttpResponse<String> response = sendChunked("template", multipart(60_000));

    assertEquals(Response.Status.OK.getStatusCode(), response.statusCode());
    assertEquals("60000", response.body());
  }

  // Shows the checks for leftover files above can fail: a body this size is written to the
  // directory they look in.
  @Test
  void testAParsedBodyIsWrittenToTheTemporaryDirectory() throws Exception {
    HttpResponse<String> response = sendChunked("spilled", multipart(60_000));

    assertEquals(Response.Status.OK.getStatusCode(), response.statusCode());
    assertEquals("1", response.body());
  }

  @Test
  void testAnUploadSentChunkedPastTheLimitIsRefusedAndLeavesNoTemporaryFile() throws Exception {
    HttpResponse<String> response = sendChunked("upload", multipart((int) UPLOAD_LIMIT + 1));

    assertEquals(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), response.statusCode());
    assertEquals(
        "{\"message\":\"Request is too large. Max size is: 0.1 MB\",\"code\":413}",
        response.body());
    assertEquals(List.of(), temporaryFiles());
  }

  @Test
  void testAnUploadWithinTheLimitIsRead() throws Exception {
    HttpResponse<String> response = sendChunked("upload", multipart(60_000));

    assertEquals(Response.Status.OK.getStatusCode(), response.statusCode());
    assertEquals("60000", response.body());
  }

  // Not multipart: read straight into the parameter, with no temporary file, but bounded the same.
  @Test
  void testABinaryUploadSentChunkedPastTheLimitIsRefused() throws Exception {
    HttpResponse<String> response =
        sendChunked("binary", "application/binary", new byte[(int) UPLOAD_LIMIT + 1]);

    assertEquals(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), response.statusCode());
    assertEquals(
        "{\"message\":\"Request is too large. Max size is: 0.1 MB\",\"code\":413}",
        response.body());
  }

  // A JSON body past its limit, sent chunked, is a 413 from the bounded stream, not the 400 or 500
  // that a JSON read cut short would give. How much of it is read is pinned by
  // BoundedEntityStreamTest.
  @Test
  void testAJsonBodySentChunkedPastTheLimitIsRefused() throws Exception {
    HttpResponse<String> response =
        sendChunked("json", MediaType.APPLICATION_JSON, jsonString((int) JSON_LIMIT + 1_000));

    assertEquals(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), response.statusCode());
    assertEquals(
        "{\"message\":\"Request is too large. Max size is: 0.064 MB\",\"code\":413}",
        response.body());
  }

  @Test
  void testAJsonBodySentChunkedAtTheLimitIsRead() throws Exception {
    HttpResponse<String> response =
        sendChunked("json", MediaType.APPLICATION_JSON, jsonString((int) JSON_LIMIT));

    assertEquals(Response.Status.OK.getStatusCode(), response.statusCode());
    assertEquals(Long.toString(JSON_LIMIT), response.body());
  }

  /** A JSON string of exactly {@code bytes} bytes. */
  private static byte[] jsonString(int bytes) {
    return ("\"" + "x".repeat(bytes - 2) + "\"").getBytes(StandardCharsets.UTF_8);
  }

  @Test
  void testAnUploadWithNoBoundaryIsRefused() throws Exception {
    HttpResponse<String> response = sendChunked("upload", "multipart/form-data", multipart(10));

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.statusCode());
    assertEquals(
        "{\"message\":\"The multipart boundary is missing or invalid\",\"code\":400}",
        response.body());
  }

  @Test
  void testAnUploadOfTooManyPartsIsRefusedAndLeavesNoTemporaryFile() throws Exception {
    String part = "--b\r\nContent-Disposition: form-data; name=\"p\"\r\n\r\nx\r\n";
    byte[] body = (part.repeat(1001) + "--b--\r\n").getBytes(StandardCharsets.US_ASCII);

    HttpResponse<String> response = sendChunked("upload", body);

    assertEquals(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), response.statusCode());
    assertEquals(
        "{\"message\":\"Uploads must have no more than 1000 parts\",\"code\":413}",
        response.body());
    assertEquals(List.of(), temporaryFiles());
  }

  @Test
  void testAnUploadWithAnOversizePartHeaderIsRefused() throws Exception {
    byte[] body =
        ("--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f.csv\"\r\nX-Pad: "
                + "x".repeat(16 * 1024)
                + "\r\n\r\na\r\n--b--\r\n")
            .getBytes(StandardCharsets.US_ASCII);

    HttpResponse<String> response = sendChunked("upload", body);

    assertEquals(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), response.statusCode());
    assertEquals(
        "{\"message\":\"Upload part headers must be no larger than 16384 bytes\",\"code\":413}",
        response.body());
  }

  // Mimepull allocates without end while it waits for this padding to end, so it never sees it.
  @Test
  void testAnUploadWithLongPaddingAfterABoundaryIsRefused() throws Exception {
    byte[] body =
        ("--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f.csv\"\r\n\r\na\r\n--b"
                + " ".repeat(9_300)
                + "\r\n\r\nb\r\n--b--\r\n")
            .getBytes(StandardCharsets.US_ASCII);

    HttpResponse<String> response = sendChunked("upload", body);

    assertEquals(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), response.statusCode());
    assertEquals(
        "{\"message\":\"Upload boundaries must be followed by no more than 1000 spaces or tabs\","
            + "\"code\":413}",
        response.body());
  }

  @Test
  void testAFormFieldPastItsLimitIsRefusedButAFileMayBeLarger() throws Exception {
    String file = "x".repeat(17 * 1024 * 1024);

    HttpResponse<String> large = sendChunked("field", withDataset("{}", file));
    HttpResponse<String> refused =
        sendChunked("field", withDataset("x".repeat(16 * 1024 * 1024 + 3), "a"));

    assertEquals(Response.Status.OK.getStatusCode(), large.statusCode());
    assertEquals("2," + file.length(), large.body());
    assertEquals(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), refused.statusCode());
    assertEquals(
        "{\"message\":\"Upload form fields must be no larger than 16777216 bytes\","
            + "\"code\":413}",
        refused.body());
    assertEquals(List.of(), temporaryFiles());
  }

  private static byte[] withDataset(String dataset, String file) {
    return ("--b\r\nContent-Disposition: form-data; name=\"dataset\"\r\n\r\n"
            + dataset
            + "\r\n--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f.csv\"\r\n\r\n"
            + file
            + "\r\n--b--\r\n")
        .getBytes(StandardCharsets.US_ASCII);
  }

  @Test
  void testATemplateIsHeldToTheMultipartLimits() throws Exception {
    String part = "--b\r\nContent-Disposition: form-data; name=\"p\"\r\n\r\nx\r\n";
    byte[] parts = (part.repeat(1001) + "--b--\r\n").getBytes(StandardCharsets.US_ASCII);
    byte[] padded =
        ("--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f.csv\"\r\n\r\na\r\n--b"
                + " ".repeat(9_300)
                + "\r\n\r\nb\r\n--b--\r\n")
            .getBytes(StandardCharsets.US_ASCII);

    HttpResponse<String> tooManyParts = sendChunked("template", parts);
    HttpResponse<String> tooMuchPadding = sendChunked("template", padded);

    assertEquals(
        Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), tooManyParts.statusCode());
    assertEquals(
        Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), tooMuchPadding.statusCode());
    assertEquals(List.of(), temporaryFiles());
  }

  /** A multipart body with one file part of the given size. */
  static byte[] multipart(int fileBytes) {
    byte[] head =
        ("--b\r\nContent-Disposition: form-data; name=\"file\"; filename=\"f.csv\"\r\n"
                + "Content-Type: text/csv\r\n\r\n")
            .getBytes(StandardCharsets.US_ASCII);
    byte[] tail = "\r\n--b--\r\n".getBytes(StandardCharsets.US_ASCII);
    byte[] body = new byte[head.length + fileBytes + tail.length];
    System.arraycopy(head, 0, body, 0, head.length);
    java.util.Arrays.fill(body, head.length, head.length + fileBytes, (byte) 'a');
    System.arraycopy(tail, 0, body, head.length + fileBytes, tail.length);
    return body;
  }

  /** Sends the body with no declared length, as a chunked request. */
  static HttpResponse<String> sendChunked(String path, byte[] body) throws Exception {
    return sendChunked(path, "multipart/form-data; boundary=b", body);
  }

  static HttpResponse<String> sendChunked(String path, String contentType, byte[] body)
      throws Exception {
    HttpRequest request =
        HttpRequest.newBuilder(URI.create(base + "/" + path))
            .header("Content-Type", contentType)
            .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body)))
            .build();
    try (HttpClient client = HttpClient.newHttpClient()) {
      return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
  }

  static List<String> temporaryFiles() {
    try (Stream<java.nio.file.Path> files = Files.list(tempDir)) {
      return files.map(file -> file.getFileName().toString()).toList();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
