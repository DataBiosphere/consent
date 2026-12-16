package org.broadinstitute.consent.http.service.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class TypedSearchRequestParserTest {

  private static final String LIBRARY = "\"view\":\"datasets\",\"scope\":{\"library\":null}";
  private static final TypedSearchLimits SMALL = new TypedSearchLimits(1_000, 5, 2, 2, 3, 4, 6);

  private final TypedSearchRequestParser parser =
      new TypedSearchRequestParser(TypedSearchLimits.DEFAULT);

  static Stream<Arguments> badRequests() {
    return Stream.of(
        arguments("{\"scope\":{\"library\":null}}", "Missing field: view"),
        arguments("{\"view\":5,\"scope\":{\"library\":null}}", "Field view must be text"),
        arguments("{\"view\":\"search\",\"scope\":{\"library\":null}}", "Unknown view: search"),
        arguments("{\"view\":\"datasets\"}", "Missing field: scope"),
        arguments(
            "{\"view\":\"studies\",\"scope\":{\"dacIds\":[1]}}",
            "Scope not accepted by view studies: dacIds"),
        arguments("{\"view\":\"assets\",\"scope\":{\"library\":null}}", "Missing field: assetType"),
        arguments(
            "{\"view\":\"assets\",\"assetType\":\"Models\",\"scope\":{\"library\":null}}",
            "Unknown asset type: Models"),
        arguments(
            "{\"view\":\"assets\",\"assetType\":\"models\",\"scope\":{\"library\":null},"
                + "\"projection\":\"library\"}",
            "Unknown projection for models: library"),
        arguments("{" + LIBRARY + ",\"unknown\":1}", "Unknown field: unknown"),
        arguments("{" + LIBRARY + ",\"search\":5}", "Field search must be text"),
        arguments("{" + LIBRARY + ",\"projection\":5}", "Field projection must be text"),
        arguments(
            "{" + LIBRARY + ",\"projection\":\"detail\"}",
            "Projection not permitted for scope library: detail"),
        arguments(
            "{\"view\":\"studies\",\"scope\":{\"library\":null},\"sort\":{\"key\":\"dac\"}}",
            "Unknown sort key for studies: dac"),
        arguments(
            "{\"view\":\"studies\",\"scope\":{\"ownedByMe\":true},\"projection\":\"library\","
                + "\"sort\":{\"key\":\"dataCustodianEmail\"}}",
            "Sort key not permitted for projection library: dataCustodianEmail"),
        arguments(
            "{\"view\":\"assets\",\"assetType\":5,\"scope\":{\"library\":null}}",
            "Field assetType must be text"),
        arguments(
            "{\"view\":\"assets\",\"assetType\":\"models\",\"scope\":{\"library\":null},"
                + "\"projection\":\"row\",\"facets\":[{\"key\":\"modelFormat\"}],"
                + "\"sort\":{\"key\":\"dac\"}}",
            "Unknown sort key for models: dac"));
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("badRequests")
  void aRequestThatBreaksTheContractIsABadRequest(String body, String message) {
    assertRefused(parser, 400, message, body, UserRoles.ADMIN);
  }

  @Test
  void aLongKeyIsCutInTheMessage() {
    String key = "k".repeat(100);

    assertRefused(
        parser,
        400,
        "Unknown field: " + "k".repeat(64) + "…",
        "{" + LIBRARY + ",\"" + key + "\":1}",
        UserRoles.RESEARCHER);
  }

  @Test
  void aScopeTheRolesCannotUseIsForbiddenBeforeAnyOtherRule() {
    assertRefused(
        parser,
        403,
        "Not permitted: dacIds",
        "{\"view\":\"datasets\",\"scope\":{\"dacIds\":[1]},\"unknown\":1,\"page\":5}",
        UserRoles.RESEARCHER,
        UserRoles.DATASUBMITTER);
  }

  @Test
  void aRequestWithOnlyTheRequiredFieldsGetsTheDefaults() {
    TypedSearchRequest request = parse("{" + LIBRARY + ",\"search\":\"\"}");

    assertEquals(SearchView.DATASETS, request.view());
    assertEquals(new SearchScope.Library(null), request.scope());
    assertNull(request.assetType());
    assertNull(request.search());
    assertEquals(List.of(), request.filters());
    assertEquals(List.of(), request.facets());
    assertNull(request.sort());
    assertEquals(new TypedSearchRequest.Page(0, 25), request.page());
    assertEquals("library", request.projection());
  }

  @Test
  void eachPartOfAFullRequestIsTyped() {
    TypedSearchRequest request =
        parse(
            "{\"view\":\"datasets\",\"scope\":{\"library\":\"broad\"},\"search\":\"seq\","
                + "\"filters\":[{\"key\":\"dataType\",\"values\":[\"WGS\",\"WES\"]},"
                + "{\"key\":\"instantApproval\",\"values\":[true]},"
                + "{\"key\":\"participantCount\",\"gte\":100.5}],"
                + "\"facets\":[{\"key\":\"dac\"},{\"key\":\"dataUseModifiers\",\"size\":50}],"
                + "\"sort\":{\"key\":\"datasetName\",\"order\":\"desc\"},"
                + "\"page\":{\"offset\":9223372036854775807,\"limit\":0}}");

    assertEquals(new SearchScope.Library("broad"), request.scope());
    assertEquals("seq", request.search());
    assertEquals(
        List.of(
            new SearchFilter.Text(DatasetSearchKey.DATA_TYPE, List.of("WGS", "WES")),
            new SearchFilter.Flags(DatasetSearchKey.INSTANT_APPROVAL, List.of(true)),
            new SearchFilter.NumberRange(
                DatasetSearchKey.PARTICIPANT_COUNT, new BigDecimal("100.5"), null)),
        request.filters());
    assertEquals(
        List.of(
            new TypedSearchRequest.Facet(DatasetSearchKey.DAC, 10),
            new TypedSearchRequest.Facet(DatasetSearchKey.DATA_USE_MODIFIERS, 50)),
        request.facets());
    assertEquals(new TypedSearchRequest.Sort(DatasetSearchKey.DATASET_NAME, true), request.sort());
    assertEquals(new TypedSearchRequest.Page(Long.MAX_VALUE, 0), request.page());
  }

  @Test
  void anAssetRequestReadsItsTypeAndADateRange() {
    TypedSearchRequest request =
        parse(
            "{\"view\":\"assets\",\"assetType\":\"funding_resources\",\"scope\":{\"library\":null},"
                + "\"filters\":[{\"key\":\"fundingDate\",\"gte\":\"2020-01-01\"}]}");

    assertEquals(SearchAssetType.FUNDING_RESOURCES, request.assetType());
    assertEquals("row", request.projection());
    assertEquals(
        List.of(
            new SearchFilter.DateRange(
                AssetFilterKey.FUNDING_DATE, LocalDate.of(2020, 1, 1), null)),
        request.filters());
  }

  @Test
  void aCountsRequestHasNoPageAndNoProjection() {
    TypedSearchRequest request =
        parser.parse(
            bytes("{\"view\":\"counts\",\"scope\":{\"ownedByMe\":true}}"),
            caller(UserRoles.DATASUBMITTER));

    assertEquals(new SearchScope.OwnedByMe(), request.scope());
    assertNull(request.page());
    assertNull(request.projection());
  }

  static Stream<Arguments> limits() {
    return Stream.of(
        arguments(
            "{" + LIBRARY + ",\"search\":\"abcde\"}", "Field search is longer than 4 characters"));
  }

  @Test
  void searchTextWithANulIsRefused() {
    assertRefused(
        new TypedSearchRequestParser(TypedSearchLimits.DEFAULT),
        400,
        "Field search has a NUL character",
        "{" + LIBRARY + ",\"search\":\"a\\u0000b\"}",
        UserRoles.ADMIN);
  }

  @ParameterizedTest(name = "{1}")
  @MethodSource("limits")
  void eachLimitComesFromTheConfiguration(String body, String message) {
    assertRefused(new TypedSearchRequestParser(SMALL), 400, message, body, UserRoles.ADMIN);
  }

  private TypedSearchRequest parse(String body) {
    return parser.parse(bytes(body), caller(UserRoles.RESEARCHER));
  }

  private static void assertRefused(
      TypedSearchRequestParser parser,
      int status,
      String message,
      String body,
      UserRoles... roles) {
    TypedSearchException e =
        assertThrows(TypedSearchException.class, () -> parser.parse(bytes(body), caller(roles)));
    assertEquals(message, e.getMessage());
    assertEquals(status, e.status());
  }

  private static SearchCaller caller(UserRoles... roles) {
    return new SearchCaller(1, "user@example.com", Set.of(roles), Set.of(), Set.of(), null);
  }

  private static byte[] bytes(String body) {
    return body.getBytes(StandardCharsets.UTF_8);
  }
}
