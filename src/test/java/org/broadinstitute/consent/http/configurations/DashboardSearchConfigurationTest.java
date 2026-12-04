package org.broadinstitute.consent.http.configurations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.dropwizard.jackson.Jackson;
import io.dropwizard.jersey.validation.Validators;
import java.util.Set;
import java.util.stream.Collectors;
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
  void testReadsThePostgresqlProvider() throws Exception {
    ConsentConfiguration config =
        mapper.readValue("dashboardSearch:\n  provider: postgresql\n", ConsentConfiguration.class);

    assertEquals(Provider.POSTGRESQL, config.getDashboardSearchConfiguration().getProvider());
  }

  @Test
  void testUnknownProviderIsRejected() {
    assertThrows(
        InvalidFormatException.class,
        () ->
            mapper.readValue(
                "dashboardSearch:\n  provider: no-such-provider\n", ConsentConfiguration.class));
  }

  @Test
  void testAMissingProviderIsInvalid() throws Exception {
    ConsentConfiguration config =
        mapper.readValue("dashboardSearch:\n  provider:\n", ConsentConfiguration.class);

    assertEquals(Set.of("dashboardSearch.provider"), violations(config));
  }

  @Test
  void testAnEmptyBlockIsInvalid() throws Exception {
    ConsentConfiguration config =
        mapper.readValue("dashboardSearch:\n", ConsentConfiguration.class);

    assertEquals(Set.of("dashboardSearch"), violations(config));
  }

  private static Set<String> violations(ConsentConfiguration config) {
    return Validators.newValidator().validate(config).stream()
        .map(violation -> violation.getPropertyPath().toString())
        .filter(path -> path.startsWith("dashboardSearch"))
        .collect(Collectors.toSet());
  }
}
