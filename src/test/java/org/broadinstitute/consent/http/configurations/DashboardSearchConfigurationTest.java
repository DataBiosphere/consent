package org.broadinstitute.consent.http.configurations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.dropwizard.jackson.Jackson;
import org.broadinstitute.consent.http.configurations.DashboardSearchConfiguration.Provider;
import org.junit.jupiter.api.Test;

class DashboardSearchConfigurationTest {

  private final ObjectMapper mapper = Jackson.newObjectMapper(new YAMLFactory());

  @Test
  void testOmittedBlockDefaultsToElasticsearch() throws Exception {
    ConsentConfiguration config =
        mapper.readValue("rateLimit:\n  enabled: true\n", ConsentConfiguration.class);

    assertEquals(Provider.ELASTICSEARCH, config.getDashboardSearchConfiguration().getProvider());
  }

  @Test
  void testProviderIsReadCaseInsensitively() throws Exception {
    ConsentConfiguration config =
        mapper.readValue(
            "dashboardSearch:\n  provider: elasticsearch\n", ConsentConfiguration.class);

    assertEquals(Provider.ELASTICSEARCH, config.getDashboardSearchConfiguration().getProvider());
  }

  @Test
  void testUnknownProviderIsRejected() {
    assertThrows(
        InvalidFormatException.class,
        () ->
            mapper.readValue(
                "dashboardSearch:\n  provider: postgresql\n", ConsentConfiguration.class));
  }
}
