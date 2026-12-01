package org.broadinstitute.consent.http.resources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import jakarta.annotation.security.RolesAllowed;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.Response;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.ShowcasePublicField;
import org.broadinstitute.consent.http.models.AuthUser;
import org.broadinstitute.consent.http.models.DuosUser;
import org.broadinstitute.consent.http.models.Error;
import org.broadinstitute.consent.http.models.ShowcaseDatasetSummary;
import org.broadinstitute.consent.http.models.ShowcaseLookupResponse;
import org.broadinstitute.consent.http.models.ShowcaseUnavailableResult;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.showcase.ShowcaseCatalogService;
import org.broadinstitute.consent.http.service.showcase.ShowcaseIdentifiersLookup;
import org.broadinstitute.consent.http.service.showcase.ShowcaseLookupLimits;
import org.broadinstitute.consent.http.service.showcase.ShowcaseSection;
import org.junit.jupiter.api.Test;

/**
 * The request handling is shared with the anonymous route and tested in {@link
 * PublicShowcaseCatalogResourceTest}. These tests call the method directly, so they cover the
 * route, the roles and the date choice; the integration tests in {@code ShowcaseSignedInTests}
 * cover 401, 403 and the per-user rate limit. Synthetic data only.
 */
class ShowcaseCatalogResourceTest {

  private static final String REQUEST =
      """
      { "mode": "identifiers", "section": "open-access-datasets",
        "identifiers": ["DUOS-000123", "DUOS-000999"] }""";
  private static final ShowcaseIdentifiersLookup LOOKUP =
      new ShowcaseIdentifiersLookup(
          ShowcaseSection.OPEN_ACCESS_DATASETS, List.of("DUOS-000123", "DUOS-000999"));

  private final ShowcaseCatalogService service = mock(ShowcaseCatalogService.class);
  private final DuosUser duosUser =
      new DuosUser(new AuthUser("researcher@example.org"), new User());

  /** The service gets true, so every dataset is dated by its creation. */
  @Test
  void testLookupIsDatedByCreation() {
    when(service.lookup(LOOKUP, true))
        .thenReturn(
            new ShowcaseLookupResponse(
                List.of(
                    new ShowcaseDatasetSummary(
                        "DUOS-000123",
                        "Example Open Cohort",
                        "open",
                        "Example DAC",
                        List.of("GRU"),
                        1200,
                        "2026-09-14",
                        null,
                        null),
                    new ShowcaseUnavailableResult("DUOS-000999"))));

    Response response = post(REQUEST);

    assertEquals(Response.Status.OK.getStatusCode(), response.getStatus());
    assertNoStore(response);
    JsonObject body = JsonParser.parseString((String) response.getEntity()).getAsJsonObject();
    // The summary keys are exactly the S2.1 allowlist, as on the anonymous route.
    assertEquals(
        Set.copyOf(ShowcasePublicField.jsonNames()),
        body.getAsJsonArray("datasets").get(0).getAsJsonObject().keySet());
    assertEquals(
        JsonParser.parseString(
            """
            { "datasets": [
              { "identifier": "DUOS-000123", "title": "Example Open Cohort",
                "accessManagement": "open", "dacName": "Example DAC",
                "consentCodes": ["GRU"], "participantCount": 1200,
                "availableDate": "2026-09-14", "accessUrl": null, "species": null },
              { "identifier": "DUOS-000999", "status": "unavailable" } ] }
            """),
        body);
  }

  @Test
  void testRejectedRequestReadsNothing() {
    Response response = post("{ \"mode\": \"unknown\" }");

    assertEquals(Response.Status.BAD_REQUEST.getStatusCode(), response.getStatus());
    assertNoStore(response);
    verifyNoInteractions(service);
  }

  @Test
  void testDeclaredLengthOverTheCapIsRefused() {
    Response response =
        new ShowcaseCatalogResource(service)
            .lookupDatasets(
                duosUser, Integer.toString(ShowcaseLookupLimits.MAX_BODY_BYTES + 1), body(REQUEST));

    assertEquals(Response.Status.REQUEST_ENTITY_TOO_LARGE.getStatusCode(), response.getStatus());
    assertEquals(
        ShowcaseCatalogLookupResource.TOO_LARGE_MESSAGE, ((Error) response.getEntity()).message());
    verifyNoInteractions(service);
  }

  /** The roles of {@code GET /api/dac}, under {@code /api}, where the proxy checks the sign-in. */
  @Test
  void testRouteAndRoles() throws NoSuchMethodException {
    Method method =
        ShowcaseCatalogResource.class.getMethod(
            "lookupDatasets", DuosUser.class, String.class, InputStream.class);

    assertEquals("api/showcase", ShowcaseCatalogResource.class.getAnnotation(Path.class).value());
    assertEquals("datasets", method.getAnnotation(Path.class).value());
    assertEquals(
        Set.of(Resource.ADMIN, Resource.MEMBER, Resource.CHAIRPERSON, Resource.RESEARCHER),
        Set.of(method.getAnnotation(RolesAllowed.class).value()));
  }

  private Response post(String json) {
    return new ShowcaseCatalogResource(service).lookupDatasets(duosUser, null, body(json));
  }

  private static InputStream body(String json) {
    return new ByteArrayInputStream(json.getBytes(StandardCharsets.UTF_8));
  }

  private static void assertNoStore(Response response) {
    assertEquals("no-store", response.getHeaderString(HttpHeaders.CACHE_CONTROL));
  }
}
