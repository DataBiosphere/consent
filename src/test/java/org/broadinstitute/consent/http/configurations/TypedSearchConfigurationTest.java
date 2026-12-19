package org.broadinstitute.consent.http.configurations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.dropwizard.jackson.Jackson;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.time.Duration;
import org.broadinstitute.consent.http.service.search.TypedSearchLimits;
import org.junit.jupiter.api.Test;

class TypedSearchConfigurationTest {

  private final ObjectMapper mapper = Jackson.newObjectMapper(new YAMLFactory());

  @Test
  void anOmittedBlockIsOffWithTheLimitsOfTheContract() throws Exception {
    ConsentConfiguration config =
        mapper.readValue("rateLimit:\n  enabled: true\n", ConsentConfiguration.class);

    assertFalse(config.getTypedSearchConfiguration().isEnabled());
    assertEquals(TypedSearchLimits.DEFAULT, config.getTypedSearchConfiguration().limits());
  }

  @Test
  void theBlockTurnsTheEndpointOnAndSetsALimit() throws Exception {
    ConsentConfiguration config =
        mapper.readValue(
            "typedSearch:\n  enabled: true\n  maxPageLimit: 500\n", ConsentConfiguration.class);

    assertTrue(config.getTypedSearchConfiguration().isEnabled());
    assertEquals(500, config.getTypedSearchConfiguration().limits().maxPageLimit());
  }

  @Test
  void theBlockSetsEachLimit() throws Exception {
    ConsentConfiguration config =
        mapper.readValue(
            """
            typedSearch:
              maxBodyBytes: 2048
              maxPageLimit: 50
              maxScopeIds: 20
              maxFilters: 8
              maxFilterValues: 30
              maxTextLength: 40
              maxFacetSize: 60
            """,
            ConsentConfiguration.class);

    assertEquals(
        new TypedSearchLimits(2048, 50, 20, 8, 30, 40, 60),
        config.getTypedSearchConfiguration().limits());
  }

  @Test
  void theTextMatchSettingsDefaultAndCanBeSet() throws Exception {
    TypedSearchConfiguration defaults = new TypedSearchConfiguration();
    ConsentConfiguration config =
        mapper.readValue(
            "typedSearch:\n  textMatchTimeoutSeconds: 2\n  minPrefixLength: 4\n",
            ConsentConfiguration.class);

    assertEquals(Duration.ofSeconds(5), defaults.textMatchTimeout());
    assertEquals(3, defaults.minPrefixLength());
    assertEquals(Duration.ofSeconds(2), config.getTypedSearchConfiguration().textMatchTimeout());
    assertEquals(4, config.getTypedSearchConfiguration().minPrefixLength());
  }

  @Test
  void aTextMatchSettingBelowOneIsInvalid() {
    TypedSearchConfiguration configuration = new TypedSearchConfiguration();
    configuration.setTextMatchTimeoutSeconds(0);
    configuration.setMinPrefixLength(0);
    Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    assertEquals(2, validator.validate(configuration).size());
  }

  @Test
  void aLimitBelowOneIsInvalid() {
    TypedSearchConfiguration configuration = new TypedSearchConfiguration();
    configuration.setMaxFilters(0);
    Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    assertEquals(1, validator.validate(configuration).size());
  }
}
