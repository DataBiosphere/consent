package org.broadinstitute.consent.http.filters;

import jakarta.servlet.http.HttpServletRequest;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.eclipse.jetty.ee10.servlet.ServletContextRequest;
import org.eclipse.jetty.server.HttpChannel;
import org.eclipse.jetty.util.thread.Scheduler;

/**
 * Ends a read of a request body that is still arriving at its deadline, whatever the body is doing.
 * Checking the time around each read would not be enough: a client can keep a read blocked inside
 * Jetty for days by sending chunk framing (a chunk extension, a byte at a time) that never yields a
 * body byte.
 *
 * <p>At the deadline, the scheduler thread delivers a {@link TimeoutException} through {@link
 * HttpChannel#onIdleTimeout}, as Jetty's own idle timeout does. When the request thread is waiting
 * for body bytes, Jetty hands that read the failure and wakes it, and the read throws on the
 * request thread. The scheduler thread doesn't read or parse the body itself: Jetty's HTTP/1 parser
 * is not safe to share with the request thread. When the request thread is not waiting (it is
 * parsing bytes that just arrived), {@code onIdleTimeout} asks the servlet layer's idle timeout
 * listener, which ServletContextRequest always registers and which declines while the request is
 * being handled, so nothing happens. The abort then tries again after {@link #RETRY_NANOS}, until
 * the read waits or the request closes the abort.
 *
 * <p>One exception comes from Jetty: if a {@code 100 Continue} response is still waiting to be
 * written at the deadline, {@code onIdleTimeout} fails that write, and Jetty then asks for more of
 * the body on this thread, which parses. Jetty's own idle timeout does the same, and with the
 * default settings it ends such a connection long before this deadline. The woken read calls {@link
 * #ended} first, which waits for this abort to finish.
 */
public final class RequestAbort implements AutoCloseable {

  /** How soon an abort that found the request thread busy tries again. */
  static final long RETRY_NANOS = TimeUnit.MILLISECONDS.toNanos(50);

  private static final RequestAbort NONE = new RequestAbort(null, t -> null);

  private final Scheduler scheduler;
  private final Function<TimeoutException, Runnable> deliver;
  private final TimeoutException timeout = new TimeoutException("request body deadline");

  // Guarded by this.
  private Scheduler.Task task;
  private boolean closed;
  private boolean fired;

  private RequestAbort(Scheduler scheduler, Function<TimeoutException, Runnable> deliver) {
    this.scheduler = scheduler;
    this.deliver = deliver;
  }

  /**
   * Schedules the abort. With no request (a test calling the resource directly), nothing is
   * scheduled; a request that didn't come through Jetty is an {@link IllegalStateException}.
   */
  public static RequestAbort after(HttpServletRequest request, long timeoutNanos) {
    if (request == null) {
      return NONE;
    }
    ServletContextRequest jetty = ServletContextRequest.getServletContextRequest(request);
    HttpChannel channel = HttpChannel.from(jetty);
    return schedule(
        jetty.getComponents().getScheduler(),
        timeoutNanos,
        timeout -> channel.onIdleTimeout(timeout).action());
  }

  /**
   * Schedules an abort that calls {@code deliver} with its timeout at the deadline, and again after
   * {@link #RETRY_NANOS} until closed. {@code deliver} returns an action to run, or null.
   */
  static RequestAbort schedule(
      Scheduler scheduler, long timeoutNanos, Function<TimeoutException, Runnable> deliver) {
    RequestAbort abort = new RequestAbort(scheduler, deliver);
    abort.arm(timeoutNanos);
    return abort;
  }

  private synchronized void arm(long delayNanos) {
    if (!closed) {
      task = scheduler.schedule(this::fire, delayNanos, TimeUnit.NANOSECONDS);
    }
  }

  // The abort and close() exclude each other, and Jetty's action runs here rather than on another
  // thread. An abort under way finishes before close() returns, while the connection is still on
  // this request, so it can never reach the next one.
  private synchronized void fire() {
    if (closed) {
      return;
    }
    fired = true;
    Runnable action = deliver.apply(timeout);
    if (action != null) {
      action.run();
    }
    arm(RETRY_NANOS);
  }

  /**
   * Whether {@code failure} is this abort's deadline, which a read of the body throws (possibly
   * wrapped) after the abort fired.
   */
  public synchronized boolean ended(Throwable failure) {
    if (!fired) {
      return false;
    }
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause == timeout) {
        return true;
      }
    }
    return false;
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
