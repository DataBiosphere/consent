package org.broadinstitute.consent.http.configurations;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.dropwizard.jackson.Jackson;
import org.junit.jupiter.api.Test;

class SearchRowsConfigurationTest {

  private final ObjectMapper mapper = Jackson.newObjectMapper(new YAMLFactory());

  @Test
  void testOmittedBlockLeavesTheWritesOff() throws Exception {
    ConsentConfiguration config =
        mapper.readValue("rateLimit:\n  enabled: true\n", ConsentConfiguration.class);

    assertFalse(config.getSearchRowsConfiguration().isWrites());
  }

  @Test
  void testReadsTheWritesSwitch() throws Exception {
    ConsentConfiguration config =
        mapper.readValue("searchRows:\n  writes: true\n", ConsentConfiguration.class);

    assertTrue(config.getSearchRowsConfiguration().isWrites());
  }
}
