package org.broadinstitute.consent.http.util;

import com.codahale.metrics.MetricRegistry;
import com.codahale.metrics.SharedMetricRegistries;
import com.codahale.metrics.Timer;
import com.google.api.client.http.GenericUrl;
import com.google.api.client.http.HttpContent;
import com.google.api.client.http.HttpHeaders;
import com.google.api.client.http.HttpRequest;
import com.google.api.client.http.HttpResponse;
import com.google.api.client.http.HttpStatusCodes;
import com.google.api.client.http.HttpTransport;
import com.google.api.client.http.javanet.NetHttpTransport;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheLoader;
import com.google.common.cache.LoadingCache;
import jakarta.ws.rs.BadRequestException;
import jakarta.ws.rs.ForbiddenException;
import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.ServerErrorException;
import jakarta.ws.rs.core.MediaType;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.Charset;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.apache.commons.io.IOUtils;
import org.apache.hc.client5.http.classic.HttpClient;
import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.classic.methods.HttpUriRequestBase;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.TlsSocketStrategy;
import org.apache.hc.core5.http.io.HttpClientResponseHandler;
import org.broadinstitute.consent.http.configurations.ServicesConfiguration;
import org.broadinstitute.consent.http.exceptions.ConsentConflictException;
import org.broadinstitute.consent.http.models.AuthUser;

public class HttpClientUtil implements ConsentLogger {

  /**
   * A path segment that holds an ID: all digits, a UUID, or an email address. The default timer
   * label replaces these segments, so that each ID does not add a timer.
   */
  private static final Pattern ID_SEGMENT =
      Pattern.compile(
          "\\d+|\\p{XDigit}{8}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{4}-\\p{XDigit}{12}|.*@.*");

  public record SimpleResponse(int code, String entity) {}

  private final ServicesConfiguration configuration;

  private final LoadingCache<URI, SimpleResponse> cache;

  private final HttpClient httpClient;

  /**
   * Connections for {@link #executeWithDeadline}: a pool of its own, larger than the default of 5
   * per host, so requests under a deadline don't spend it waiting for a connection.
   */
  private static final int DEADLINE_MAX_CONNECTIONS = 20;

  private final HttpClient deadlineClient;

  private final ScheduledExecutorService timeoutExecutor;

  public HttpClientUtil(ServicesConfiguration configuration) {
    this(configuration, null);
  }

  /**
   * With the TLS the deadline client uses: null for Apache's default, or a test's, to reach a
   * server with its own certificate.
   */
  HttpClientUtil(ServicesConfiguration configuration, TlsSocketStrategy tls) {
    this.configuration = configuration;
    httpClient = HttpClients.createDefault();
    deadlineClient =
        HttpClients.custom()
            .setConnectionManager(
                PoolingHttpClientConnectionManagerBuilder.create()
                    .setMaxConnPerRoute(DEADLINE_MAX_CONNECTIONS)
                    .setMaxConnTotal(DEADLINE_MAX_CONNECTIONS)
                    .setTlsSocketStrategy(tls)
                    .build())
            // The default retries a 429 or 503 after its Retry-After, in a sleep the deadline's
            // cancel can't interrupt; and a caller under a deadline answers those itself.
            .disableAutomaticRetries()
            .build();
    // Shared pool of daemon threads for request timeouts. A per-request pool leaks
    // threads because ScheduledThreadPoolExecutor core threads never terminate.
    AtomicInteger threadNumber = new AtomicInteger(1);
    ScheduledThreadPoolExecutor executor =
        new ScheduledThreadPoolExecutor(
            configuration.getPoolSize(),
            runnable -> {
              Thread thread =
                  new Thread(runnable, "http-client-timeout-" + threadNumber.getAndIncrement());
              thread.setDaemon(true);
              return thread;
            });
    // Remove canceled timeout tasks from the queue at once. Without this policy, each
    // canceled task holds its request reference until the full timeout delay elapses.
    executor.setRemoveOnCancelPolicy(true);
    timeoutExecutor = executor;
    CacheLoader<URI, SimpleResponse> loader =
        new CacheLoader<>() {
          @Override
          public SimpleResponse load(URI uri) throws Exception {
            return getHttpResponse(new HttpGet(uri));
          }
        };
    this.cache =
        CacheBuilder.newBuilder()
            .expireAfterWrite(configuration.getCacheExpireMinutes(), TimeUnit.MINUTES)
            .build(loader);
  }

  /**
   * This returns the result of previously executed GET requests from a cache or executes them if
   * they are not yet cached.
   *
   * @param request The HttpGet request
   * @return SimpleResponse
   * @throws IOException The exception
   */
  public SimpleResponse getCachedResponse(HttpGet request) throws IOException {
    try {
      return cache.get(request.getUri());
    } catch (Exception e) {
      // Something went wrong with the cached version, log for followup
      logWarn(e.getMessage());
      return getHttpResponse(request);
    }
  }

  /**
   * This handles GET requests that could be subject to connection timeout errors by limiting the
   * request to a configured default number of seconds.
   *
   * @param request The HttpGet request
   * @return SimpleResponse
   * @throws IOException The exception
   */
  public SimpleResponse getHttpResponse(HttpGet request) throws IOException {
    ScheduledFuture<?> cancelTask =
        timeoutExecutor.schedule(
            request::cancel, configuration.getTimeoutSeconds(), TimeUnit.SECONDS);
    try {
      return httpClient.execute(
          request,
          httpResponse ->
              new SimpleResponse(
                  httpResponse.getCode(),
                  IOUtils.toString(
                      httpResponse.getEntity().getContent(), Charset.defaultCharset())));
    } finally {
      cancelTask.cancel(false);
    }
  }

  /**
   * Sends the request and reads its response with the handler, all within the deadline. At the
   * deadline the request is cancelled, which closes its connection, so the call ends however the
   * peer behaves: a write blocked on a peer that has stopped reading fails then. A write timeout on
   * {@code NetHttpTransport} can't do this, since its writer is left blocked and the request waits
   * on it. The timer is named as for {@link #executeRequest(HttpRequest)}.
   *
   * @throws IOException when the request fails, or is cancelled at the deadline
   */
  public <T> T executeWithDeadline(
      HttpUriRequestBase request, Duration deadline, HttpClientResponseHandler<? extends T> handler)
      throws IOException {
    String timerLabel;
    try {
      timerLabel = timerLabel(new GenericUrl(request.getUri()));
    } catch (URISyntaxException e) {
      throw new IOException(e);
    }
    Timer timer = defaultMetricRegistry().timer(timerName(request.getMethod(), timerLabel));
    ScheduledFuture<?> cancelTask =
        timeoutExecutor.schedule(request::cancel, deadline.toMillis(), TimeUnit.MILLISECONDS);
    // close() stops the context. Do not also call stop(), because each call records a time.
    try (Timer.Context _ = timer.time()) {
      return deadlineClient.execute(request, handler);
    } finally {
      cancelTask.cancel(false);
    }
  }

  public HttpRequest buildGetRequest(GenericUrl genericUrl, AuthUser authUser) throws Exception {
    HttpTransport transport = new NetHttpTransport();
    HttpRequest request = transport.createRequestFactory().buildGetRequest(genericUrl);
    request.setHeaders(buildHeaders(authUser));
    return request;
  }

  public HttpRequest buildDeleteRequest(GenericUrl genericUrl, AuthUser authUser) throws Exception {
    HttpTransport transport = new NetHttpTransport();
    HttpRequest request = transport.createRequestFactory().buildDeleteRequest(genericUrl);
    request.setHeaders(buildHeaders(authUser));
    return request;
  }

  public HttpRequest buildUnAuthedGetRequest(GenericUrl genericUrl) throws Exception {
    HttpTransport transport = new NetHttpTransport();
    HttpRequest request = transport.createRequestFactory().buildGetRequest(genericUrl);
    request.setHeaders(new HttpHeaders().set("X-App-ID", "DUOS"));
    return request;
  }

  public HttpRequest buildPostRequest(GenericUrl genericUrl, HttpContent content, AuthUser authUser)
      throws Exception {
    HttpTransport transport = new NetHttpTransport();
    HttpRequest request = transport.createRequestFactory().buildPostRequest(genericUrl, content);
    request.setHeaders(buildHeaders(authUser));
    return request;
  }

  public HttpRequest buildPutRequest(GenericUrl genericUrl, HttpContent content, AuthUser authUser)
      throws Exception {
    HttpTransport transport = new NetHttpTransport();
    HttpRequest request = transport.createRequestFactory().buildPutRequest(genericUrl, content);
    request.setHeaders(buildHeaders(authUser));
    return request;
  }

  public HttpRequest buildUnAuthedPostRequest(GenericUrl genericUrl, HttpContent content)
      throws Exception {
    HttpTransport transport = new NetHttpTransport();
    HttpRequest request = transport.createRequestFactory().buildPostRequest(genericUrl, content);
    request.setHeaders(new HttpHeaders().set("X-App-ID", "DUOS"));
    return request;
  }

  /**
   * Sends the request and returns the response for every status. Use this when the caller must read
   * an error body. {@link #handleHttpRequest} throws on some 4xx statuses before the caller can
   * read the body. The timer for the request is named for the URL without its query string.
   *
   * @param request The HttpRequest
   * @return HttpResponse
   */
  public HttpResponse executeRequest(HttpRequest request) {
    return executeRequest(request, timerLabel(request.getUrl()));
  }

  /**
   * Same as {@link #executeRequest(HttpRequest)}, but the timer is named for the given label. Use
   * this method when the URL path holds an ID, such as an email address. A timer stays in the
   * metric registry for the life of the process, so a label from each unique URL makes the registry
   * grow without limit, and an ID in the name shows on the admin metrics page.
   *
   * @param request The HttpRequest
   * @param timerLabel A label that does not change between calls to the same endpoint
   * @return HttpResponse
   */
  public HttpResponse executeRequest(HttpRequest request, String timerLabel) {
    String timerName = timerName(request.getRequestMethod(), timerLabel);
    Timer timer = defaultMetricRegistry().timer(timerName);
    HttpResponse response;
    try {
      request.setThrowExceptionOnExecuteError(false);
      // close() stops the context. Do not also call stop(), because each call records a time.
      try (Timer.Context _ = timer.time()) {
        response = request.execute();
      }
    } catch (IOException e) {
      throw new ServerErrorException(
          "Server Error (" + e.getMessage() + ")", HttpStatusCodes.STATUS_CODE_SERVER_ERROR);
    }
    if (response == null) {
      throw new ServerErrorException("Server Error", HttpStatusCodes.STATUS_CODE_SERVER_ERROR);
    }
    return response;
  }

  /**
   * Sends the request, and throws on a 400, 401, 403, 404 or 409 status. The timer for the request
   * is named for the URL without its query string.
   *
   * @param request The HttpRequest
   * @return HttpResponse
   */
  public HttpResponse handleHttpRequest(HttpRequest request) {
    return handleHttpRequest(request, timerLabel(request.getUrl()));
  }

  /**
   * Same as {@link #handleHttpRequest(HttpRequest)}, but the timer is named for the given label.
   * See {@link #executeRequest(HttpRequest, String)}.
   *
   * @param request The HttpRequest
   * @param timerLabel A label that does not change between calls to the same endpoint
   * @return HttpResponse
   */
  public HttpResponse handleHttpRequest(HttpRequest request, String timerLabel) {
    HttpResponse response = executeRequest(request, timerLabel);
    return switch (response.getStatusCode()) {
      case HttpStatusCodes.STATUS_CODE_BAD_REQUEST -> {
        logErrorResponse(request, response, timerLabel);
        throw new BadRequestException(response.getStatusMessage());
      }
      case HttpStatusCodes.STATUS_CODE_UNAUTHORIZED -> {
        logErrorResponse(request, response, timerLabel);
        throw new NotAuthorizedException(
            Objects.requireNonNullElse(response.getStatusMessage(), "Unauthorized"), "Bearer");
      }
      case HttpStatusCodes.STATUS_CODE_FORBIDDEN -> {
        logErrorResponse(request, response, timerLabel);
        throw new ForbiddenException(response.getStatusMessage());
      }
      case HttpStatusCodes.STATUS_CODE_NOT_FOUND -> {
        logErrorResponse(request, response, timerLabel);
        throw new NotFoundException(response.getStatusMessage());
      }
      case HttpStatusCodes.STATUS_CODE_CONFLICT -> {
        logErrorResponse(request, response, timerLabel);
        throw new ConsentConflictException(response.getStatusMessage());
      }
      default -> response;
    };
  }

  /**
   * The default shared registry. Dropwizard sets it at startup. Without Dropwizard, as in unit
   * tests, this sets it. Two threads can try to set it at the same time, and only one can win, so
   * the other uses the registry that won.
   */
  private MetricRegistry defaultMetricRegistry() {
    MetricRegistry registry = SharedMetricRegistries.tryGetDefault();
    if (registry != null) {
      return registry;
    }
    try {
      logWarn("Default SharedMetricRegistries is null, setting default");
      return SharedMetricRegistries.setDefault("org.broadinstitute.consent", new MetricRegistry());
    } catch (IllegalStateException e) {
      return SharedMetricRegistries.getDefault();
    }
  }

  private static String timerName(String method, String timerLabel) {
    return String.format(
        "org.broadinstitute.consent.http.util.HttpClientUtil-%s-%s", method, timerLabel);
  }

  /**
   * The scheme, host, port and path of the URL. The query string and the user info are not part of
   * the label, because a caller can send any query value, and each new value adds a timer. A path
   * segment that holds an ID (see {@link #ID_SEGMENT}) becomes "{id}", for the same reason, and so
   * that no email shows in a timer name or a log line.
   */
  static String timerLabel(GenericUrl url) {
    String port = url.getPort() == -1 ? "" : ":" + url.getPort();
    List<String> pathParts = Objects.requireNonNullElse(url.getPathParts(), List.of());
    String path =
        pathParts.stream()
            .map(part -> ID_SEGMENT.matcher(part).matches() ? "{id}" : part)
            .collect(Collectors.joining("/"));
    return url.getScheme() + "://" + url.getHost() + port + path;
  }

  private HttpHeaders buildHeaders(AuthUser authUser) {
    return new HttpHeaders()
        .setAuthorization("Bearer " + authUser.getAuthToken())
        .setAccept(MediaType.APPLICATION_JSON)
        .set("X-App-ID", "DUOS");
  }

  /**
   * Logs the method and the timer label, not the full URL. The full URL can hold an email in the
   * path, or query values that a client sent.
   */
  private void logErrorResponse(HttpRequest request, HttpResponse response, String timerLabel) {
    String stackTrace =
        StackWalker.getInstance()
            .walk(
                frames ->
                    frames
                        .limit(8)
                        .map(StackWalker.StackFrame::toString)
                        .collect(Collectors.joining(" -> ")));
    String method = request.getRequestMethod();
    logWarn(
        String.format(
            "HttpClient Request Failed: %s %s [%s %s]. Stack Trace: %s",
            response.getStatusCode(), response.getStatusMessage(), method, timerLabel, stackTrace));
  }
}
