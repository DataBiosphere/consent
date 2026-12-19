package org.broadinstitute.consent.http.configurations;

import jakarta.validation.constraints.Min;
import java.time.Duration;
import org.broadinstitute.consent.http.service.search.TypedSearchLimits;

/**
 * Optional {@code typedSearch} block. {@code enabled} is {@code false} when the block or the field
 * is missing, and then Consent does not register {@code POST /api/search}. The limits default to
 * those of the typed search contract, section 6.
 */
public class TypedSearchConfiguration {

  private static final TypedSearchLimits DEFAULTS = TypedSearchLimits.DEFAULT;

  private boolean enabled = false;

  @Min(1)
  private int maxBodyBytes = DEFAULTS.maxBodyBytes();

  @Min(1)
  private int maxPageLimit = DEFAULTS.maxPageLimit();

  @Min(1)
  private int maxScopeIds = DEFAULTS.maxScopeIds();

  @Min(1)
  private int maxFilters = DEFAULTS.maxFilters();

  @Min(1)
  private int maxFilterValues = DEFAULTS.maxFilterValues();

  @Min(1)
  private int maxTextLength = DEFAULTS.maxTextLength();

  @Min(1)
  private int maxFacetSize = DEFAULTS.maxFacetSize();

  /** The time for all the queries of one request (typed search contract, section 8). */
  @Min(1)
  private int timeoutSeconds = 30;

  /** The time for each query that matches the search text. */
  @Min(1)
  private int textMatchTimeoutSeconds = 5;

  /** A shorter last word of the search text matches only a whole word, not as a prefix. */
  @Min(1)
  private int minPrefixLength = 3;

  public TypedSearchLimits limits() {
    return new TypedSearchLimits(
        maxBodyBytes,
        maxPageLimit,
        maxScopeIds,
        maxFilters,
        maxFilterValues,
        maxTextLength,
        maxFacetSize);
  }

  public Duration timeout() {
    return Duration.ofSeconds(timeoutSeconds);
  }

  public void setTimeoutSeconds(int timeoutSeconds) {
    this.timeoutSeconds = timeoutSeconds;
  }

  public Duration textMatchTimeout() {
    return Duration.ofSeconds(textMatchTimeoutSeconds);
  }

  public void setTextMatchTimeoutSeconds(int textMatchTimeoutSeconds) {
    this.textMatchTimeoutSeconds = textMatchTimeoutSeconds;
  }

  public int minPrefixLength() {
    return minPrefixLength;
  }

  public void setMinPrefixLength(int minPrefixLength) {
    this.minPrefixLength = minPrefixLength;
  }

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public void setMaxBodyBytes(int maxBodyBytes) {
    this.maxBodyBytes = maxBodyBytes;
  }

  public void setMaxPageLimit(int maxPageLimit) {
    this.maxPageLimit = maxPageLimit;
  }

  public void setMaxScopeIds(int maxScopeIds) {
    this.maxScopeIds = maxScopeIds;
  }

  public void setMaxFilters(int maxFilters) {
    this.maxFilters = maxFilters;
  }

  public void setMaxFilterValues(int maxFilterValues) {
    this.maxFilterValues = maxFilterValues;
  }

  public void setMaxTextLength(int maxTextLength) {
    this.maxTextLength = maxTextLength;
  }

  public void setMaxFacetSize(int maxFacetSize) {
    this.maxFacetSize = maxFacetSize;
  }
}
