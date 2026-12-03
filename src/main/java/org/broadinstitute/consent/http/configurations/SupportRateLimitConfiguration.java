package org.broadinstitute.consent.http.configurations;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

/**
 * Per-client-IP limit for the support form: the open {@code support/} routes, which need no DUOS
 * account, and the signed-in {@code api/support/} routes, which share the same allowance. Like the
 * showcase limit, it is on in every environment and keyed the same way (see {@link
 * PublicRateLimitConfiguration} for the trusted proxies). Unlike the other limits, its {@code
 * requestsPerMinute} applies on each pod and is not split across them: one person's form, its
 * attachments and a retry can all reach one pod, and a per-pod share would refuse them there. Each
 * pod gives a client IP a burst of {@code requestsPerMinute}, then refills at {@code
 * requestsPerMinute} a minute, so one IP can make almost twice that in any minute that starts with
 * a full bucket on a pod, and {@code n} times as many across {@code n} pods.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public class SupportRateLimitConfiguration {

  /**
   * Each upload is held in memory, up to {@code googleStore.maxUploadBytes} (25 MB by default),
   * until Zendesk answers: eight at once is about 200 MB on a pod. The form sends one attachment at
   * a time, so one person's form holds one.
   */
  public static final int DEFAULT_MAX_CONCURRENT_UPLOADS = 8;

  // The form sends one upload per attachment and then the request, and a retry sends them all
  // again: this leaves room for about ten attachments and a retry.
  public static final int DEFAULT_REQUESTS_PER_MINUTE = 30;

  @NotNull @Positive private Integer requestsPerMinute = DEFAULT_REQUESTS_PER_MINUTE;

  /**
   * How many {@code POST /support/upload} requests one pod handles at once. Past it, an upload is
   * refused with a 503 before its body is read.
   */
  @NotNull @Positive private Integer maxConcurrentUploads = DEFAULT_MAX_CONCURRENT_UPLOADS;

  /**
   * How many {@code POST /support/upload} requests one client IP may have in progress on a pod. The
   * form sends one attachment at a time, so two leaves room for a retry.
   */
  @NotNull @Positive private Integer maxConcurrentUploadsPerClient = 2;

  /**
   * How long an upload's body may take to arrive. 25 MB at 256 kbit/s takes about 13 minutes, so 15
   * minutes refuses no honest upload while ending one that trickles in for good.
   */
  @NotNull @Positive private Integer uploadReceiveTimeoutSeconds = 15 * 60;

  public int getRequestsPerMinute() {
    return requestsPerMinute;
  }

  public void setRequestsPerMinute(int requestsPerMinute) {
    this.requestsPerMinute = requestsPerMinute;
  }

  public int getMaxConcurrentUploads() {
    return maxConcurrentUploads;
  }

  public void setMaxConcurrentUploads(int maxConcurrentUploads) {
    this.maxConcurrentUploads = maxConcurrentUploads;
  }

  public int getMaxConcurrentUploadsPerClient() {
    return maxConcurrentUploadsPerClient;
  }

  public void setMaxConcurrentUploadsPerClient(int maxConcurrentUploadsPerClient) {
    this.maxConcurrentUploadsPerClient = maxConcurrentUploadsPerClient;
  }

  public int getUploadReceiveTimeoutSeconds() {
    return uploadReceiveTimeoutSeconds;
  }

  public void setUploadReceiveTimeoutSeconds(int uploadReceiveTimeoutSeconds) {
    this.uploadReceiveTimeoutSeconds = uploadReceiveTimeoutSeconds;
  }
}
