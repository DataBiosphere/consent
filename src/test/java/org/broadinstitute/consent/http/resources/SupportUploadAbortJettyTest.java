package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.ws.rs.ext.ReaderInterceptor;
import jakarta.ws.rs.ext.ReaderInterceptorContext;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.broadinstitute.consent.http.configurations.StoreConfiguration;
import org.broadinstitute.consent.http.configurations.SupportRateLimitConfiguration;
import org.broadinstitute.consent.http.filters.UploadSizeLimitFeature;
import org.broadinstitute.consent.http.service.SupportRequestService;
import org.eclipse.jetty.ee10.servlet.ServletContextHandler;
import org.eclipse.jetty.ee10.servlet.ServletHolder;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.glassfish.jersey.server.ResourceConfig;
import org.glassfish.jersey.servlet.ServletContainer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * Sends an upload to a real server whose body never yields a byte: after one chunk, the client
 * sends a chunk extension a byte at a time and never ends it. Jetty reads that framing inside the
 * resource's blocked read, and each byte resets the idle timeout, so only the scheduled abort can
 * end the request.
 */
class SupportUploadAbortJettyTest {

  private final SupportRequestService supportRequestService = mock(SupportRequestService.class);
  private Server server;
  private int port;

  @BeforeEach
  void start() throws Exception {
    SupportRateLimitConfiguration limits = new SupportRateLimitConfiguration();
    limits.setUploadReceiveTimeoutSeconds(1);
    ResourceConfig config =
        new ResourceConfig()
            .register(new SupportResource(supportRequestService, new StoreConfiguration(), limits))
            // The size limit wraps the body, as in production.
            .register(new UploadSizeLimitFeature(new StoreConfiguration().getMaxUploadBytes()))
            .register(new BusyFirstRead());
    server = new Server(0);
    ServletContextHandler context = new ServletContextHandler();
    context.addServlet(new ServletHolder(new ServletContainer(config)), "/*");
    server.setHandler(context);
    server.start();
    port = ((ServerConnector) server.getConnectors()[0]).getLocalPort();
  }

  @AfterEach
  void stop() throws Exception {
    server.stop();
  }

  // A client sending only chunk framing (an extension a byte at a time, never ended), or real data
  // a byte at a time, is answered with a 408 at the deadline.
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "1\\r\\nx\\r\\n1;x=|a|false",
        "|1\\r\\nx\\r\\n|false",
        // The request thread is busy, not waiting for the body, when the deadline passes.
        "1\\r\\nx\\r\\n1;x=|a|true"
      })
  void testAnUploadStillArrivingAtTheDeadlineIsRefused(
      String opening, String trickle, boolean busyAtDeadline) throws Exception {
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(100);
      OutputStream out = socket.getOutputStream();
      InputStream in = socket.getInputStream();
      long start = System.nanoTime();
      out.write(
          ("POST /support/upload HTTP/1.1\r\nHost: localhost\r\n"
                  + (busyAtDeadline ? BusyFirstRead.HEADER + ": true\r\n" : "")
                  + "Content-Type: application/binary\r\nTransfer-Encoding: chunked\r\n\r\n"
                  + unescape(opening))
              .getBytes(StandardCharsets.US_ASCII));
      out.flush();

      // The deadline is 1 second. Without the abort, this loop runs until its own limit, since
      // every byte keeps the connection alive.
      int first = -1;
      boolean answered = false;
      while (!answered && System.nanoTime() - start < Duration.ofSeconds(10).toNanos()) {
        try {
          out.write(unescape(trickle).getBytes(StandardCharsets.US_ASCII));
          out.flush();
          first = in.read();
          answered = true;
        } catch (SocketTimeoutException e) {
          // Still open, with no answer yet.
        }
      }
      Duration elapsed = Duration.ofNanos(System.nanoTime() - start);

      assertTrue(answered, "the request was still open after " + elapsed);
      assertTrue(elapsed.compareTo(Duration.ofSeconds(1)) > 0, "answered early, after " + elapsed);
      assertTrue(elapsed.compareTo(Duration.ofSeconds(5)) < 0, "answered only after " + elapsed);
      socket.setSoTimeout(5_000);
      String response = (char) first + new String(in.readNBytes(11), StandardCharsets.US_ASCII);
      assertEquals("HTTP/1.1 408", response);
      // The rest of the body was never read, so the server closes the connection.
      in.readAllBytes();
    }
    verify(supportRequestService, never()).postAttachmentToSupport(any());
  }

  /**
   * With {@link #HEADER}, holds the first read of the body past the 1-second deadline without
   * waiting on Jetty, so the abort's first try finds no read waiting and must try again.
   */
  private static final class BusyFirstRead implements ReaderInterceptor {
    static final String HEADER = "X-Test-Busy-At-Deadline";

    @Override
    public Object aroundReadFrom(ReaderInterceptorContext context) throws IOException {
      if (context.getHeaders().containsKey(HEADER)) {
        context.setInputStream(
            new FilterInputStream(context.getInputStream()) {
              private boolean held;

              @Override
              public int read(byte[] b, int off, int len) throws IOException {
                if (!held) {
                  held = true;
                  try {
                    Thread.sleep(1_500);
                  } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                  }
                }
                return super.read(b, off, len);
              }
            });
      }
      return context.proceed();
    }
  }

  private static String unescape(String value) {
    return value == null ? "" : value.replace("\\r\\n", "\r\n");
  }

  // A body that arrives in time is sent to support. The deadline times only the body: a call to
  // support that outlasts it still succeeds.
  @Test
  void testAnUploadThatArrivesInTimeIsSent() throws Exception {
    when(supportRequestService.postAttachmentToSupport(any()))
        .thenAnswer(
            call -> {
              Thread.sleep(1_500);
              return null;
            });
    try (Socket socket = new Socket("localhost", port)) {
      socket.setSoTimeout(5_000);
      socket
          .getOutputStream()
          .write(
              ("POST /support/upload HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n"
                      + "Content-Type: application/binary\r\nContent-Length: 4\r\n\r\ntest")
                  .getBytes(StandardCharsets.US_ASCII));
      String response = new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);

      assertTrue(response.startsWith("HTTP/1.1 201"), response);
    }
    verify(supportRequestService).postAttachmentToSupport("test".getBytes());
  }
}
