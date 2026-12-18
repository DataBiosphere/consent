package org.broadinstitute.consent.http.configurations;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.dropwizard.jersey.validation.Validators;
import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ConsentConfigurationTest {

  private final Validator validator = Validators.newValidator();

  @Test
  void testTheDefaultFileLimitIsBelowTheRequestLimit() {
    assertTrue(new ConsentConfiguration().isFileLimitBelowRequestLimit());
  }

  // A file can't be larger than the request that carries it. Checked through Bean Validation, as
  // Dropwizard does at startup.
  @Test
  void testAFileLimitAtOrAboveTheRequestLimitFailsValidation() {
    ConsentConfiguration config = new ConsentConfiguration();
    config.getUploadConfiguration().setMaxRequestBytes(10_000);
    config.getCloudStoreConfiguration().setMaxUploadBytes(10_000);

    Set<ConstraintViolation<ConsentConfiguration>> violations = validator.validate(config);

    assertEquals(
        1,
        violations.stream()
            .filter(v -> v.getPropertyPath().toString().equals("fileLimitBelowRequestLimit"))
            .count());
    config.getCloudStoreConfiguration().setMaxUploadBytes(9_999);
    assertTrue(
        validator.validate(config).stream()
            .noneMatch(v -> v.getPropertyPath().toString().equals("fileLimitBelowRequestLimit")));
  }

  private Set<String> violatedRules(ConsentConfiguration config) {
    return validator.validate(config).stream()
        .map(v -> v.getPropertyPath().toString())
        .collect(Collectors.toSet());
  }

  // The configuration of step 7 of the switch, with every Elasticsearch access off.
  @Test
  void testElasticSearchAccessCanBeDisabledOnceItsReplacementsAreOn() {
    ConsentConfiguration config = new ConsentConfiguration();
    config.getElasticSearchConfiguration().setSearchesDisabled(true);
    config.getElasticSearchConfiguration().setIndexingDisabled(true);
    config.getElasticSearchConfiguration().setClusterChecksDisabled(true);
    config.getSearchRowsConfiguration().setWrites(true);
    config
        .getDashboardSearchConfiguration()
        .setProvider(DashboardSearchConfiguration.Provider.POSTGRESQL);

    Set<String> violated = violatedRules(config);

    assertFalse(violated.contains("indexingDisabledOnlyWithSearchRowWrites"));
    assertFalse(violated.contains("searchesDisabledWithIndexing"));
    assertFalse(violated.contains("dashboardSearchOffElasticSearchWhenSearchesDisabled"));
    assertFalse(violated.contains("clusterChecksDisabledOnlyWithAccessDisabled"));
  }

  @Test
  void testDisabledClusterChecksNeedSearchesAndIndexingDisabled() {
    ConsentConfiguration config = new ConsentConfiguration();
    config.getElasticSearchConfiguration().setClusterChecksDisabled(true);
    config.getElasticSearchConfiguration().setSearchesDisabled(true);

    assertTrue(violatedRules(config).contains("clusterChecksDisabledOnlyWithAccessDisabled"));

    config.getElasticSearchConfiguration().setSearchesDisabled(false);
    config.getElasticSearchConfiguration().setIndexingDisabled(true);
    assertTrue(violatedRules(config).contains("clusterChecksDisabledOnlyWithAccessDisabled"));
  }

  @Test
  void testDisabledIndexingNeedsSearchRowWritesAndDisabledSearches() {
    ConsentConfiguration config = new ConsentConfiguration();
    config.getElasticSearchConfiguration().setIndexingDisabled(true);

    Set<String> violated = violatedRules(config);

    assertTrue(violated.contains("indexingDisabledOnlyWithSearchRowWrites"));
    assertTrue(violated.contains("searchesDisabledWithIndexing"));
  }

  @Test
  void testTypedSearchNeedsSearchRowWrites() {
    ConsentConfiguration config = new ConsentConfiguration();
    config.getTypedSearchConfiguration().setEnabled(true);

    assertTrue(violatedRules(config).contains("typedSearchEnabledOnlyWithSearchRowWrites"));

    config.getSearchRowsConfiguration().setWrites(true);
    assertFalse(violatedRules(config).contains("typedSearchEnabledOnlyWithSearchRowWrites"));
  }

  @Test
  void testDisabledSearchesNeedThePostgresqlDashboard() {
    ConsentConfiguration config = new ConsentConfiguration();
    config.getElasticSearchConfiguration().setSearchesDisabled(true);

    assertTrue(
        violatedRules(config).contains("dashboardSearchOffElasticSearchWhenSearchesDisabled"));
  }
}
