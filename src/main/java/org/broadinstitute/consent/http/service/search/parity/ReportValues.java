package org.broadinstitute.consent.http.service.search.parity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;

/** The values that the parity report may show. */
public final class ReportValues {

  /** The facet keys whose values are fixed codes, so the report shows them. */
  static final Set<String> SHOWN_FACET_KEYS =
      Set.of("accessManagement", "dataUse", "dataUseModifiers");

  private static final int HASH_LENGTH = 12;

  private ReportValues() {}

  /**
   * The bucket value for a key on the allow list; else the first 12 hex characters of the SHA-256
   * of the value, as a value can be free text such as a name.
   */
  public static String facetValue(String key, String value) {
    if (SHOWN_FACET_KEYS.contains(key)) {
      return value;
    }
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash).substring(0, HASH_LENGTH);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }
}
