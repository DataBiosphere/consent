package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.annotation.JsonValue;
import com.google.gson.annotations.SerializedName;
import java.util.Locale;

/** The outcome of one pair of the parity replay, written in kebab-case. */
public enum PairStatus {
  @SerializedName("same")
  SAME,
  @SerializedName("different")
  DIFFERENT,
  @SerializedName("expected-change")
  EXPECTED_CHANGE,
  @SerializedName("refused")
  REFUSED,
  @SerializedName("empty")
  EMPTY,
  @SerializedName("not-available")
  NOT_AVAILABLE,
  @SerializedName("not-bound")
  NOT_BOUND,
  @SerializedName("error")
  ERROR;

  /** The kebab-case name, as the report writes it. */
  @JsonValue
  public String value() {
    return name().toLowerCase(Locale.ROOT).replace('_', '-');
  }
}
