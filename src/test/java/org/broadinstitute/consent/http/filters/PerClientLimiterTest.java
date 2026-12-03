package org.broadinstitute.consent.http.filters;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PerClientLimiterTest {

  private final PerClientLimiter limiter = new PerClientLimiter(2);

  @Test
  void testAClientIsRefusedPastItsLimitAndOthersAreNot() {
    assertTrue(limiter.tryAcquire("a"));
    assertTrue(limiter.tryAcquire("a"));

    assertFalse(limiter.tryAcquire("a"));
    assertTrue(limiter.tryAcquire("b"));
  }

  @Test
  void testAReleaseGivesThePlaceBack() {
    limiter.tryAcquire("a");
    limiter.tryAcquire("a");

    limiter.release("a");

    assertEquals(1, limiter.inProgress("a"));
    assertTrue(limiter.tryAcquire("a"));
  }

  // A client with nothing in progress holds no entry, and a stray release can't go below zero.
  @Test
  void testAClientWithNothingInProgressHoldsNothing() {
    limiter.tryAcquire("a");
    limiter.release("a");
    limiter.release("a");

    assertEquals(0, limiter.inProgress("a"));
    assertTrue(limiter.tryAcquire("a"));
    assertTrue(limiter.tryAcquire("a"));
    assertFalse(limiter.tryAcquire("a"));
  }
}
