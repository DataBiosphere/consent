package org.broadinstitute.consent.integration.showcase;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.dropwizard.jdbi3.JdbiFactory;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.configurations.RateLimitConfiguration;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.db.UserRoleDAO;
import org.broadinstitute.consent.http.resources.Resource;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.broadinstitute.consent.integration.ContainerTests;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.gson2.Gson2Config;
import org.jdbi.v3.gson2.Gson2Plugin;
import org.jdbi.v3.guava.GuavaPlugin;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The signed-in showcase lookup through the real Jetty stack: authentication, the role check and
 * the per-user rate limit, which a resource unit test does not run.
 *
 * <p>The rate limit test empties one user's bucket, and buckets last for the whole test JVM, so it
 * uses its own user, which no other test calls. The database has no datasets, so the 200s carry
 * zero counts; the DAO and resource tests cover the dataset data. This test uses the JDK client:
 * the Apache client behind {@code getClient()} retries a 429 after its {@code Retry-After} delay.
 */
class ShowcaseSignedInTests extends ContainerTests {

  private static final String PATH = "/api/showcase/datasets";
  private static final String STATS_REQUEST = "{ \"mode\": \"stats\" }";
  private static final String RATE_LIMITED_RESEARCHER = "ci-showcase-researcher@example.com";
  private static final HttpClient HTTP = HttpClient.newHttpClient();

  @BeforeAll
  static void setUpUserAndSam() {
    WIRE_MOCK.stubFor(
        get(urlPathEqualTo("/api/users/v2/self/combinedState"))
            .willReturn(
                aResponse()
                    .withHeader("Content-Type", "application/json")
                    .withStatus(200)
                    .withBody(
                        """
                        {
                          "samUser": {"email": "ci-user@example.com", "enabled": true},
                          "termsOfServiceDetails": {"isCurrentVersion": true, "permitsSystemUsage": true}
                        }
                        """)));

    Jdbi jdbi =
        new JdbiFactory()
            .build(
                APPLICATION.getEnvironment(),
                APPLICATION.getConfiguration().getDataSourceFactory(),
                "showcase-seed");
    jdbi.installPlugin(new SqlObjectPlugin());
    jdbi.installPlugin(new Gson2Plugin());
    jdbi.installPlugin(new GuavaPlugin());
    jdbi.getConfig().get(Gson2Config.class).setGson(GsonUtil.buildGson());
    UserDAO userDAO = jdbi.onDemand(UserDAO.class);
    UserRoleDAO userRoleDAO = jdbi.onDemand(UserRoleDAO.class);
    if (userDAO.findUserByEmail(RATE_LIMITED_RESEARCHER) == null) {
      userDAO.insertUser(RATE_LIMITED_RESEARCHER, "CI Showcase Researcher", null);
    }
    int userId = userDAO.findUserByEmail(RATE_LIMITED_RESEARCHER).getUserId();
    int roleId = userRoleDAO.findRoleIdByName(Resource.RESEARCHER);
    if (userRoleDAO.findRoleByUserIdAndRoleId(userId, roleId) == null) {
      userRoleDAO.insertSingleUserRole(roleId, userId);
    }
  }

  @Test
  void testResearcherGetsTheLookup() throws Exception {
    HttpResponse<String> response = post("ci-researcher@example.com");

    assertEquals(200, response.statusCode());
    assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(null));
    assertTrue(response.body().contains("\"datasetCount\""), response.body());
  }

  @Test
  void testRequestWithoutSignInIsUnauthorized() throws Exception {
    HttpResponse<String> response =
        HTTP.send(
            HttpRequest.newBuilder(URI.create(serviceUrl(PATH)))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(STATS_REQUEST))
                .build(),
            BodyHandlers.ofString());

    assertEquals(401, response.statusCode());
  }

  /** A signing official without one of the four roles gets no dataset data. */
  @Test
  void testUserWithoutAnAllowedRoleIsForbidden() throws Exception {
    HttpResponse<String> response = post("ci-signing-official@example.com");

    assertEquals(403, response.statusCode());
    assertFalse(response.body().contains("datasetCount"), response.body());
  }

  /**
   * The limit is per user: when one user's bucket is empty, another user still gets through. The
   * requests go out 8 at a time, so the bucket refills fewer than 50 tokens unless a request takes
   * about 2 seconds. More at once would use up the test database's connections, because
   * authentication reads the database before the rate limit runs.
   */
  @Test
  void testRequestsOverThePerUserLimitGet429() throws Exception {
    RateLimitConfiguration config = APPLICATION.getConfiguration().getRateLimitConfiguration();
    int capacityPerPod =
        (int) Math.ceil(config.getRequestsPerMinute() / (double) config.getPodCount());

    Callable<HttpResponse<String>> call = () -> post(RATE_LIMITED_RESEARCHER);
    List<HttpResponse<String>> responses = new ArrayList<>();
    try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
      for (Future<HttpResponse<String>> future :
          pool.invokeAll(Collections.nCopies(capacityPerPod + capacityPerPod / 2, call))) {
        responses.add(future.get());
      }
    }

    Map<Integer, Long> statusCounts =
        responses.stream()
            .collect(Collectors.groupingBy(HttpResponse::statusCode, Collectors.counting()));
    assertEquals(Set.of(200, 429), statusCounts.keySet(), "Status counts: " + statusCounts);
    assertTrue(
        responses.stream()
            .filter(response -> response.statusCode() == 429)
            .allMatch(response -> response.headers().firstValue("Retry-After").isPresent()));

    assertEquals(200, post("ci-member@example.com").statusCode());
  }

  /** The OAUTH2_CLAIM_* headers that the proxy sets on an authenticated /api request. */
  private HttpResponse<String> post(String email) throws Exception {
    return HTTP.send(request(email), BodyHandlers.ofString());
  }

  private static HttpRequest request(String email) {
    String bearer = UUID.randomUUID().toString();
    return HttpRequest.newBuilder(URI.create(serviceUrl(PATH)))
        .header("Content-Type", "application/json")
        .header("Authorization", "Bearer " + bearer)
        .header("OAUTH2_CLAIM_email", email)
        .header("OAUTH2_CLAIM_name", "CI Showcase User")
        .header("OAUTH2_CLAIM_access_token", bearer)
        .header("OAUTH2_CLAIM_aud", "test-aud")
        .POST(HttpRequest.BodyPublishers.ofString(STATS_REQUEST))
        .build();
  }
}
