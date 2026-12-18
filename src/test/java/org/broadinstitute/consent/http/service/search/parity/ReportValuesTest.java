package org.broadinstitute.consent.http.service.search.parity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class ReportValuesTest {

  @Test
  void allowedKeyShowsValue() {
    assertEquals("controlled", ReportValues.facetValue("accessManagement", "controlled"));
    assertEquals("GRU", ReportValues.facetValue("dataUse", "GRU"));
    assertEquals("NPU", ReportValues.facetValue("dataUseModifiers", "NPU"));
  }

  @Test
  void otherKeyShowsHash() {
    String shown = ReportValues.facetValue("dac", "Broad DAC");

    assertTrue(shown.matches("[0-9a-f]{12}"), shown);
    assertNotEquals("Broad DAC", shown);
    // The first 12 hex characters of the SHA-256 of "Broad DAC".
    assertEquals("88d902e86387", shown);
  }
}
