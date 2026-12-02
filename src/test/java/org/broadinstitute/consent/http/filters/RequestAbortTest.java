package org.broadinstitute.consent.http.filters;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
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
        RequestAbort.schedule(scheduler, TimeUnit.MILLISECONDS.toNanos(50), ran::countDown);

    abort.close();

    assertFalse(ran.await(300, TimeUnit.MILLISECONDS));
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
            () -> {
              entered.countDown();
              try {
                release.await();
              } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
              }
              events.add("aborted");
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
}
