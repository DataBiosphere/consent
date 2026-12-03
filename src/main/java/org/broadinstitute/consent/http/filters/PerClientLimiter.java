package org.broadinstitute.consent.http.filters;

import java.util.HashMap;
import java.util.Map;

/**
 * Counts each client's requests in progress and refuses one past the limit. A client has an entry
 * only while it has a request in progress, so the map holds no more entries than there are requests
 * in progress.
 */
public final class PerClientLimiter {

  private final int limit;
  private final Map<String, Integer> inProgress = new HashMap<>();

  public PerClientLimiter(int limit) {
    this.limit = limit;
  }

  /** Counts a request for the client, unless it already has {@code limit} in progress. */
  public synchronized boolean tryAcquire(String client) {
    int count = inProgress.getOrDefault(client, 0);
    if (count >= limit) {
      return false;
    }
    inProgress.put(client, count + 1);
    return true;
  }

  /** Ends a request counted by {@link #tryAcquire}. */
  public synchronized void release(String client) {
    inProgress.computeIfPresent(client, (_, count) -> count > 1 ? count - 1 : null);
  }

  synchronized int inProgress(String client) {
    return inProgress.getOrDefault(client, 0);
  }
}
