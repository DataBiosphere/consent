package org.broadinstitute.consent.http.filters;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.eclipse.jetty.util.thread.ScheduledExecutorScheduler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class RequestAbortTest {

  private final ScheduledExecutorScheduler scheduler = new ScheduledExecutorScheduler();

  @BeforeEach
  void start() throws Exception {
    scheduler.start();
  }

  @AfterEach
  void stop() throws Exception {
    scheduler.stop();
  }

  @Test
  void testAnAbortClosedBeforeItsDeadlineNeverRuns() throws Exception {
    CountDownLatch ran = new CountDownLatch(1);
    RequestAbort abort =
        RequestAbort.schedule(
            scheduler,
            TimeUnit.MILLISECONDS.toNanos(50),
            timeout -> {
              ran.countDown();
              return null;
            });

    abort.close();

    assertFalse(ran.await(300, TimeUnit.MILLISECONDS));
  }

  // Jetty takes the deadline only while the request thread waits for body bytes, so the abort
  // tries again until the request closes it, and never after.
  @Test
  void testAnAbortTriesAgainUntilClosed() throws Exception {
    AtomicInteger calls = new AtomicInteger();
    CountDownLatch third = new CountDownLatch(3);
    RequestAbort abort =
        RequestAbort.schedule(
            scheduler,
            0,
            timeout -> {
              calls.incrementAndGet();
              third.countDown();
              return null;
            });
    assertTrue(third.await(5, TimeUnit.SECONDS));

    abort.close();
    int closedAt = calls.get();
    Thread.sleep(TimeUnit.NANOSECONDS.toMillis(RequestAbort.RETRY_NANOS) * 4);

    assertEquals(closedAt, calls.get());
  }

  // The action Jetty returns runs on the abort's own thread, before the abort tries again.
  @Test
  void testTheReturnedActionRuns() throws Exception {
    CountDownLatch ran = new CountDownLatch(1);
    try (RequestAbort ignored = RequestAbort.schedule(scheduler, 0, timeout -> ran::countDown)) {
      assertTrue(ran.await(5, TimeUnit.SECONDS));
    }
  }

  // An abort already running when the request closes it finishes before close() returns, so it
  // can't reach a later request on the same connection.
  @Test
  void testCloseWaitsForAnAbortUnderWay() throws Exception {
    CountDownLatch entered = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    List<String> events = new CopyOnWriteArrayList<>();
    RequestAbort abort =
        RequestAbort.schedule(
            scheduler,
            0,
            timeout -> {
              if (events.isEmpty()) {
                entered.countDown();
                try {
                  release.await();
                } catch (InterruptedException e) {
                  Thread.currentThread().interrupt();
                }
                events.add("aborted");
              }
              return null;
            });
    assertTrue(entered.await(5, TimeUnit.SECONDS));

    Thread closer =
        new Thread(
            () -> {
              abort.close();
              events.add("closed");
            });
    closer.start();
    closer.join(200);
    assertTrue(closer.isAlive(), "close() returned while the abort was still running");

    release.countDown();
    closer.join(5_000);
    assertEquals(List.of("aborted", "closed"), events);
  }

  // Only the abort's own timeout, found anywhere in the cause chain after it fired, ends the read.
  @Test
  void testEndedRecognizesOnlyItsOwnTimeout() throws Exception {
    AtomicReference<TimeoutException> delivered = new AtomicReference<>();
    CountDownLatch fired = new CountDownLatch(1);
    try (RequestAbort abort =
        RequestAbort.schedule(
            scheduler,
            0,
            timeout -> {
              delivered.set(timeout);
              fired.countDown();
              return null;
            })) {
      assertTrue(fired.await(5, TimeUnit.SECONDS));

      assertTrue(abort.ended(delivered.get()));
      assertTrue(abort.ended(new IOException(delivered.get())));
      assertFalse(abort.ended(new IOException(new TimeoutException("Jetty's idle timeout"))));
      assertFalse(abort.ended(new IOException("reset")));
    }
  }

  @Test
  void testEndedIsFalseBeforeTheDeadline() {
    AtomicReference<TimeoutException> seen = new AtomicReference<>();
    try (RequestAbort abort =
        RequestAbort.schedule(
            scheduler,
            TimeUnit.SECONDS.toNanos(60),
            timeout -> {
              seen.set(timeout);
              return null;
            })) {
      assertFalse(abort.ended(new IOException(new TimeoutException())));
      assertEquals(null, seen.get());
    }
  }
}
