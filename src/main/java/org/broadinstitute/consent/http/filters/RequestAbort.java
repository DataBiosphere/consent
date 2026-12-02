package org.broadinstitute.consent.http.filters;

import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.TimeUnit;
import org.broadinstitute.consent.http.exceptions.RequestTimeoutException;
import org.eclipse.jetty.ee10.servlet.ServletContextRequest;
import org.eclipse.jetty.server.HttpChannel;
import org.eclipse.jetty.util.thread.Scheduler;

/**
 * Fails a request whose body is still arriving at its deadline, whatever the body is doing.
 * Checking the time around each read would not be enough: a client can keep a read blocked inside
 * Jetty for days by sending chunk framing (a chunk extension, a byte at a time) that never yields a
 * body byte. Failing the request fails that read with a {@link RequestTimeoutException}, so the
 * thread and what it holds are freed and the client is answered with a 408.
 */
public final class RequestAbort implements AutoCloseable {

  private static final RequestAbort NONE = new RequestAbort();

  // Guarded by this.
  private Scheduler.Task task;
  private boolean closed;

  private RequestAbort() {}

  /**
   * Schedules the abort. With no request (a test calling the resource directly), nothing is
   * scheduled; a request that didn't come through Jetty is an {@link IllegalStateException}.
   */
  public static RequestAbort after(HttpServletRequest request, long timeoutNanos, String message) {
    if (request == null) {
      return NONE;
    }
    ServletContextRequest jetty = ServletContextRequest.getServletContextRequest(request);
    return schedule(
        jetty.getComponents().getScheduler(),
        timeoutNanos,
        () -> fail(jetty, new RequestTimeoutException(message)));
  }

  static RequestAbort schedule(Scheduler scheduler, long timeoutNanos, Runnable fail) {
    RequestAbort abort = new RequestAbort();
    Scheduler.Task task =
        scheduler.schedule(() -> abort.fire(fail), timeoutNanos, TimeUnit.NANOSECONDS);
    synchronized (abort) {
      abort.task = task;
    }
    return abort;
  }

  // The abort and close() exclude each other. An abort already under way finishes before close()
  // returns, while the connection is still on this request, so it can never fail the next one.
  private synchronized void fire(Runnable fail) {
    if (!closed) {
      fail.run();
    }
  }

  // Fails the request as Jetty's own idle timeout does, which wakes a read blocked on its body; the
  // read throws the cause. It fails only this request, not others on the same connection.
  private static void fail(ServletContextRequest request, Throwable cause) {
    Runnable wake = HttpChannel.from(request).onFailure(cause);
    if (wake != null) {
      wake.run();
    }
  }

  /** Cancels the abort once the request no longer needs it. */
  @Override
  public synchronized void close() {
    closed = true;
    if (task != null) {
      task.cancel();
    }
  }
}
