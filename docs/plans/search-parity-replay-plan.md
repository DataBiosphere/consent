# Search Parity Replay — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An admin-only endpoint that replays the search pair catalog against Elasticsearch (ES)
and the typed search as synthetic callers, and an integration test that runs it against the
synthetic corpus.

**Architecture:** The catalog moves to `src/main/resources/search-pairs/`. A new package
`org.broadinstitute.consent.http.service.search.parity` holds small units: the catalog reader,
the bindings, the synthetic caller, the reader of each side's result, the comparison and the
rules. `SearchParityReplayService` runs them one pair at a time, and
`SearchParityReplayResource` exposes it at `POST /api/dataset/search/parity-replay`.

**Tech Stack:** Java 21, Dropwizard/Jersey, Guice (`ConsentModule`), JDBI, Jackson, JUnit 5,
Mockito (strict stubs), Testcontainers (PostgreSQL, Elasticsearch).

**Spec:** [`search-parity-replay-design.md`](search-parity-replay-design.md) (approved
2026-12-18). Read it with this plan.

**Ticket:** [DT-3856](https://broadworkbench.atlassian.net/browse/DT-3856). Commit messages use
`[DT-3856][risk=…] <subject>`, as the repository history does.

## Global Constraints

- Admin role only (`@RolesAllowed(ADMIN)`). The endpoint is read-only.
- The report, the logs and the error messages hold no document content, no search text, no
  emails and no names. Facet values outside the allow list are hashed (SHA-256, first 12 hex
  characters).
- The endpoint refuses `userIds` and `emails` bindings with a 400. Only the service method with
  `allowUserBindings = true` (the corpus test) accepts them.
- A pair with no `user.userId` runs as user ID `0` with a null email.
- Only a `TypedSearchException` with status 501 gives `not-available`. A 404 gives `refused`.
  Any other exception gives `error`, with the exception class only.
- A pair with a `browser` step is `not-available` (`browser step`).
- Both sides with no rows and zero counts give `empty`, which is not a pass.
- One pair at a time. No parallel requests.
- `Resource -> Service -> DAO` layers. Update `src/main/resources/assets/api-docs.yaml`.
  Synthetic test data only. No `lenient()` stubs.
- Statuses, exactly: `same`, `different`, `expected-change`, `refused`, `empty`,
  `not-available`, `not-bound`, `error`.

## Review Focus

1. **An ES body with no `aggs`, compared on `facets`.** Expect `different` with the facet keys
   that ES did not return, not an exception. Test in Task 5.
2. **A binding that maps two catalog values to the same real value.** Expect a 400 before any
   pair runs, because two catalog users or DACs would merge. Test in Task 4.
3. **A `pairs` filter that matches no pair.** Expect a 400 (`no pair matches`), not an empty
   report that looks like a pass. Test in Task 7.
4. **A typed side that times out (504) on one pair.** Expect `error` for that pair, and the
   replay continues with the next pair. Test in Task 7.
5. **A dataset ID in an ES hit that is not an integer** (a study document, or a bad `_id`).
   Expect `error` for that pair, with the exception class only. Test in Task 5.

---

### Task 1: Move the catalog to the main code and add the rule names

**Files:**
- Move: `src/test/resources/fixtures/search-pairs/` → `src/main/resources/search-pairs/`
  (`git mv`, all JSON files and `README.md`)
- Move: `src/test/java/.../http/typedsearch/SearchPairs.java` →
  `src/main/java/org/broadinstitute/consent/http/service/search/parity/SearchPairCatalog.java`
- Create: `src/main/java/.../service/search/parity/ParityRule.java`
- Modify: `src/test/java/.../http/typedsearch/SearchPairCatalogTest.java`
- Modify: `src/main/resources/search-pairs/README.md` (document `rule`)

**Interfaces:**
- Produces: `public final class SearchPairCatalog` with `public static List<Pair> pairs()` and
  `public record Pair(String file, String id, JsonNode request, JsonNode node)` (same behavior as
  `SearchPairs` today, `eachSort` expanded), plus `searchTexts` and `clauseValues` as today.
  Read the files from the class path with the resource root `search-pairs`; it must work from a
  JAR, so list the files from a fixed array of the nine file names, not `Files.list`.
- Produces: `public enum ParityRule` with these constants and `public static ParityRule
  fromName(String)` (kebab-case names): `NON_PUBLIC_GRANT`, `CUSTODIAN_OWNER`, `REFUSED_404`,
  `ES_HIT_CAP`, `ES_BUCKET_CAP`, `ES_CARDINALITY`, `FACET_VALUE_CAP`, `CASE_SORT`,
  `EMPTY_SORT_KEY`, `NAMELESS_STUDY`, `ES_IGNORES_SORT`, `LABEL_SORT`, `PAGE_SORT`,
  `WHOLE_VALUE_FILTER`, `PARTIAL_ASSET_FILTER`, `BIOSPECIMEN_RANGE`.

- [ ] **Step 1:** `git mv` the folder and the class; fix the package and make the class public.
  `SearchPairCatalogTest` reads `SearchPairCatalog`.
- [ ] **Step 2:** Run `./mvnw -q test -Dtest=SearchPairCatalogTest`. Expected: PASS (no
  behavior change).
- [ ] **Step 3: Write the failing test** `everyChangeNamesAKnownRule` in
  `SearchPairCatalogTest`: for each pair and each `changes` entry, `entry.path("rule")` is
  textual and `ParityRule.fromName(...)` does not throw.
- [ ] **Step 4:** Run it. Expected: FAIL (no entry has `rule`).
- [ ] **Step 5:** Add `rule` to every entry with a one-time script (do not commit the script).
  Map by the `expect` text:

  | `expect` starts with | `rule` |
  | --- | --- |
  | "a study that is not public, with its datasets and assets, is in the results" | `non-public-grant` |
  | "rows of a study where the user is only a data custodian", "a study the user created or keeps", "the total adds the studies, datasets and asset entries where the user is only a custodian" | `custodian-owner` |
  | "404 for" | `refused-404` |
  | "the total is exact; ES reports at most 10,000 hits" | `es-hit-cap` |
  | "the rows come from every matching study", "the options come from every matching study", "asset counts cover every matching study" | `es-bucket-cap` |
  | "the total is exact; ES cardinality is an estimate", "studies is an exact count" | `es-cardinality` |
  | "a facet has 10,000 values at most" | `facet-value-cap` |
  | "the server sorts with regard to case" | `case-sort` |
  | "a row without a value for the sort key comes last" | `empty-sort-key` |
  | "a study without a name comes last" | `nameless-study` |
  | "sorted by dataCustodianEmail", "sorted by species", "sorted by piName", "sorted by phenotype" | `es-ignores-sort` |
  | "accessManagement sorts by the stored value" | `label-sort` |
  | "the server sorts every row before it takes the page" | `page-sort` |
  | "a dataType, dataUse or dac filter matches a whole value" | `whole-value-filter` |
  | "a filter value matches part of an asset value" | `partial-asset-filter` |
  | "a biospecimen without a post-mortem interval" | `biospecimen-range` |

- [ ] **Step 6:** Run `./mvnw -q test -Dtest=SearchPairCatalogTest`. Expected: PASS.
- [ ] **Step 7: Commit** `[DT-3856][risk=no] Move the search pair catalog to the main code and name the rule of each change`

### Task 2: Raw ES search for the replay

**Files:**
- Modify: `src/main/java/.../service/ElasticSearchService.java` (beside `searchDatasetsStream`)
- Test: `src/test/java/.../service/ElasticSearchServiceTest.java`

**Interfaces:**
- Produces: `public String searchDatasetsRaw(String body) throws IOException` — calls
  `requireSearches()`, sends `GET /<datasetIndex>/_search` with `send(request, false)`, throws
  `IOException("Elasticsearch search failed: " + status)` on a status other than 200, throws an
  `IOException` with the fixed message of the scan's `pageProblem` check when a 200 body has
  `timed_out: true` or `_shards.failed` above 0 (design 5.3: such a pair is `error`), and returns
  the whole response body (hits, `hits.total`, `aggregations`). No `_validate/query` step.
  `send(request, true)` logs the message of an ES 400, which can quote query values, so the
  replay uses `false`: no message of a failed request reaches a log, and the replay reports only
  the class of the exception.

- [ ] **Step 1: Write the failing tests** in `ElasticSearchServiceTest`, with the mocked
  `RestClient` as the other tests use it: `searchDatasetsRawReturnsTheWholeResponse` (the mock
  returns `{"hits":{"total":{"value":3},"hits":[]},"aggregations":{"dac":{"buckets":[]}}}`; the
  method returns that string unchanged) and `searchDatasetsRawThrowsOnAnErrorStatus` (status 400
  → `IOException`), `searchDatasetsRawThrowsOnATimedOutSearch` (`timed_out: true` →
  `IOException`), and `searchDatasetsRawThrowsOnAFailedShard` (`_shards.failed: 1` →
  `IOException`).
- [ ] **Step 2:** Run `./mvnw -q test -Dtest=ElasticSearchServiceTest#searchDatasetsRaw*`.
  Expected: FAIL (method not defined).
- [ ] **Step 3:** Implement the method.
- [ ] **Step 4:** Run the tests again. Expected: PASS.
- [ ] **Step 5: Commit** `[DT-3856][risk=low] Return the raw Elasticsearch response for the parity replay`

### Task 3: Typed search as a given caller

**Files:**
- Modify: `src/main/java/.../service/TypedSearchService.java:54`
- Test: `src/test/java/.../service/TypedSearchServiceTest.java`

**Interfaces:**
- Produces: `public TypedSearchResponse search(SearchCaller caller, byte[] body)`. The body of
  today's `search(User, byte[])` moves here; `search(User, byte[])` becomes
  `return search(SearchCaller.of(user), body);`.

- [ ] **Step 1: Write the failing test** `searchAsCallerUsesTheGivenCaller`: a
  `SearchCaller(0, null, Set.of(RESEARCHER), Set.of(), Set.of(), null)` and a `datasets` body;
  verify that `authorizationService.authorize` gets that same caller.
- [ ] **Step 2:** Run `./mvnw -q test -Dtest=TypedSearchServiceTest`. Expected: FAIL (no such
  overload).
- [ ] **Step 3:** Add the overload.
- [ ] **Step 4:** Run `./mvnw -q test -Dtest='TypedSearchServiceTest,TypedSearchResourceTest'`.
  Expected: PASS.
- [ ] **Step 5: Commit** `[DT-3856][risk=low] Let the typed search run as a given caller`

### Task 4: Bindings and the synthetic caller

**Files:**
- Create: `.../service/search/parity/ParityBindings.java`
- Create: `.../service/search/parity/BoundPair.java`
- Create: `.../service/search/parity/SyntheticCaller.java`
- Test: `src/test/java/.../service/search/parity/ParityBindingsTest.java`,
  `SyntheticCallerTest.java`

**Interfaces:**
- Consumes: `SearchPairCatalog.Pair` (Task 1).
- Produces:
  - `public record ParityBindings(Map<String,Integer> userIds, Map<String,String> emails,
    Map<String,Integer> dacIds, Map<String,Integer> institutionIds, Map<String,Integer>
    datasetIds, Map<String,String> datasetIdentifiers, Map<String,Integer> studyIds)`. The
    compact constructor replaces null maps with empty maps and throws
    `IllegalArgumentException("Two catalog values bind to the same value")` when one map has two
    keys with the same value. `public boolean hasUserBindings()` is true when `userIds` or
    `emails` is not empty.
  - `public sealed interface BoundPair` with `record Bound(Pair pair, JsonNode esBody, JsonNode
    typed, JsonNode user)` and `record NotBound(Pair pair, SortedSet<String> missing)`; `missing`
    holds kinds and catalog values, for example `dacIds:3`, never an email.
  - `public static BoundPair ParityBindings.apply(Pair pair, ParityBindings b)`. Replace values
    in deep copies of the ES body, the `typed` (or `dashboard`) node and the `user` node:
    - user IDs: `user.userId`, ES `createUserId`, `study.dataSubmitterId`;
    - emails: `user.email`, ES `study.dataCustodianEmail`;
    - DAC IDs: `user.dacIds`, `user.chairDacIds`, `typed.scope.dacIds`, `dashboard.dacIds`, ES
      `dacId`;
    - institution IDs: `user.institutionId`, ES `submitter.institution.id`;
    - dataset IDs: `typed.scope.datasetIds`, ES `_id` and `datasetId`;
    - dataset identifiers: `typed.scope.datasetIdentifiers`, ES `datasetIdentifier` — match the
      catalog key without regard to case, and keep the case of the catalog value in the output
      (the `lower-case` pairs test case);
    - study IDs: `typed.scope.studyId`, ES `study.studyId`.
    Any such value with no binding goes to `missing`.
  - `public static SearchCaller SyntheticCaller.of(JsonNode boundUser)` (user ID `0` and null
    email when absent) and `public static User SyntheticCaller.user(JsonNode boundUser)` (an
    in-memory `User` with the same ID, email, institution ID and a `UserRole` for each role and
    DAC, as `SearchCaller.of(User)` reads them back).

- [ ] **Step 1: Write the failing tests.** `ParityBindingsTest`:
  `bindsTheDacOfTheScopeTheUserAndTheEsBody` (pair `manage-dac`, `dacIds {3→12}`, `userIds
  {31→900}`: the ES body has `dacId [12]`, the typed scope `dacIds [12]`, the user `userId 900`,
  `dacIds [12]`, `chairDacIds [12]`); `missingBindingGivesNotBound` (no `dacIds` →
  `NotBound` with `missing` = `["dacIds:3", "userIds:31"]`);
  `identifierBindingIgnoresCase` (pair `dataset-page-identifier-lower-case`, binding
  `DUOS-000101→DUOS-009001`: both sides hold `duos-009001`); `twoKeysWithOneValueIsRefused`.
  `SyntheticCallerTest`: `noUserIdGivesZero`; `chairGetsChairAndDacIds`;
  `userRoundTripsThroughSearchCallerOf` (`SearchCaller.of(SyntheticCaller.user(u))` equals
  `SyntheticCaller.of(u)` for each distinct catalog user).
- [ ] **Step 2:** Run `./mvnw -q test -Dtest='ParityBindingsTest,SyntheticCallerTest'`.
  Expected: FAIL.
- [ ] **Step 3:** Implement the three types.
- [ ] **Step 4:** Run the tests again. Expected: PASS.
- [ ] **Step 5: Commit** `[DT-3856][risk=no] Bind the catalog values and build synthetic callers`

### Task 5: Read each side into one result shape

**Files:**
- Create: `.../service/search/parity/SideResult.java`, `EsSide.java`, `TypedSide.java`
- Test: `src/test/java/.../service/search/parity/EsSideTest.java`, `TypedSideTest.java`

**Interfaces:**
- Produces:
  - `public record SideResult(List<String> ids, Long total, Map<String, Map<String, Long>>
    facets, Map<String, Long> counts, boolean refused, boolean totalIsLowerBound)`, with a
    five-argument constructor that sets `totalIsLowerBound` to false; `public boolean isEmpty()`
    is true when `ids` is empty, `total` is null or 0, every facet is empty and every count is 0.
    `SideResult.ofRefused()` is a factory for a refused typed side. (A static `refused()` cannot
    exist beside the accessor of the `refused` component.)
  - `public static ObjectNode EsSide.withTieBreak(JsonNode esBody, JsonNode typed)`: if the
    typed request has a `sort` and the ES body has none, add the ES sort of the same key (the
    `DatasetSearchKey` path + `.keyword` for text keys); then always add `{"datasetId":
    {"order":"asc"}}` as the last sort entry for a dataset body (README tie-break).
  - `public static SideResult EsSide.read(String raw, JsonNode typed, JsonNode esBody)`: `ids`
    from `hits.hits[]._id` (as strings; a non-integer `_id` throws `IllegalStateException`). For
    a `studies` typed view, `ids` come from the keys of the `aggregations.studies` buckets
    (composite or terms), and `total` from `aggregations.total_studies.value`. In the study page
    bodies, `study_details` is a `top_hits` with no buckets: there the study ID is
    `hits.hits[]._source.study.studyId` of that aggregation, read when the body has no `studies`
    aggregation. Otherwise `total` is
    `hits.total.value`, and `totalIsLowerBound` is true when `hits.total.relation` is `gte`.
    `facets` come from each `aggregations.<name>.buckets`. A response has bucket keys and counts
    but not the `terms.field` of the request, so the reader takes the field of each aggregation
    from the bound ES body (`esBody`). The key is the typed facet key whose `DatasetSearchKey`
    path equals that field without `.keyword`; this also maps a name such as
    `access_management` to `accessManagement`.
  - `public static SideResult EsSide.readDashboard(Object esValue)` and
    `TypedSide.readDashboard(Object pgValue)`: flatten a dashboard return value (`DataLibrary`,
    `InstitutionLibrary`, `DacSearchCounts`, `long`) to `counts`, with keys from the record
    component names (for example `dataLibrary.datasets`). The ES dashboard provider returns only
    the flattened counts, without its study buckets, so a dashboard side carries no study IDs.
    `es-bucket-cap` thus explains no dashboard difference (design section 8.1).
  - `public static SideResult TypedSide.read(TypedSearchResponse r)`: `Rows` → `ids` from
    `results[].datasetId` (or `studyId` for `studies`), `total`, `facets` from
    `FacetBucket(value, count)`; `Counts` → `counts` from `totals`.

- [ ] **Step 1: Write the failing tests.** `EsSideTest`: `readsIdsTotalAndFacets` (a response
  with two hits `_id` `"7"` and `"9"`, total 2, aggregation `dac` on field `dac.dacName.keyword`
  with bucket `Broad DAC: 2` → `ids [7, 9]`, `total 2`, `facets {dac: {Broad DAC: 2}}`);
  `bodyWithoutAggsGivesNoFacets` (Review Focus 1: `facets` is empty, no exception);
  `nonIntegerIdThrows` (Review Focus 5); `addsTheTypedSortAndTheTieBreak` (pair
  `sort-dataset-name` without its ES sort → sort `[{"datasetName.keyword":{"order":"asc"}},
  {"datasetId":{"order":"asc"}}]`); `keepsAnExistingSortAndAddsOnlyTheTieBreak`.
  `TypedSideTest`: `readsRows`, `readsCounts`, `readsDashboardRecord`.
- [ ] **Step 2:** Run `./mvnw -q test -Dtest='EsSideTest,TypedSideTest'`. Expected: FAIL.
- [ ] **Step 3:** Implement. Use Jackson (`ObjectMapper`) for JSON.
- [ ] **Step 4:** Run the tests again. Expected: PASS.
- [ ] **Step 5: Commit** `[DT-3856][risk=no] Read the Elasticsearch and typed results in one shape`

### Task 6: Comparison and rules

**Files:**
- Create: `.../service/search/parity/ParityComparison.java`, `PairResult.java`,
  `RuleContext.java`, `ReportValues.java`
- Create: `src/main/java/.../db/ParityRuleDAO.java` (read-only queries for the rules)
- Test: `src/test/java/.../service/search/parity/ParityComparisonTest.java`,
  `ReportValuesTest.java`; `src/test/java/.../db/ParityRuleDAOTest.java` (extends
  `DAOTestHelper`)

**Interfaces:**
- Consumes: `SideResult` (Task 5), `ParityRule` (Task 1), `SearchCaller` (Task 4).
- Produces:
  - `public enum PairStatus { SAME, DIFFERENT, EXPECTED_CHANGE, REFUSED, EMPTY, NOT_AVAILABLE,
    NOT_BOUND, ERROR }`, serialized in kebab-case.
  - `public record Difference(String field, List<String> onlyEs, List<String> onlyTyped, Long
    es, Long typed, String key)`.
  - `public record PairResult(String id, PairStatus status, String reason, List<Difference>
    differences, List<String> rules, String changeStatus)`. `changeStatus` is the `status`
    (`decided` or `proposed`) of the `changes` entries that explain an `expected-change`, and
    null otherwise.
  - `public static PairResult ParityComparison.compare(Pair pair, SearchCaller caller, SideResult
    es, SideResult typed, RuleContext ctx)`: compare each field in `compare` (design 5.4); then,
    for the differences, try each rule of the pair's `changes`; `EXPECTED_CHANGE` only if every
    difference is explained by at least one rule whose check passes; `REFUSED` if typed is
    refused and `refused-404` passes, else `DIFFERENT`; `EMPTY` if both sides are empty.
  - `public interface RuleContext` with `Set<Integer> nonPublicStudiesWithGrant(SearchCaller c,
    Collection<Integer> datasetIds)`, `Set<Integer> datasetsOfCustodianOrCreator(SearchCaller c,
    Collection<Integer> datasetIds)`, `boolean isNonPublicWithoutGrant(SearchCaller c, JsonNode
    scope)`, `Set<Integer> datasetsMatchingOnlyAsWords(String key, List<String> values,
    Collection<Integer> datasetIds)`, `Set<Integer> datasetsMatchingAssetValuePartly(JsonNode
    filter, Collection<Integer> datasetIds)`. `ParityRuleDAO` implements the SQL; reuse the
    visibility SQL of `VisibleDatasetDAO` where it exists, do not copy it.
  - Rule checks built in this task (the rules that pairs which run today use): `NON_PUBLIC_GRANT`,
    `CUSTODIAN_OWNER`, `REFUSED_404`, `ES_HIT_CAP`, `ES_BUCKET_CAP`, `ES_CARDINALITY` (precision
    threshold 3,000, the ES default: at or below it the counts must be equal; above it the
    difference must be at most 6% of the typed count), `WHOLE_VALUE_FILTER`,
    `PARTIAL_ASSET_FILTER`. Every other rule explains nothing yet, so its differences stay
    `DIFFERENT` (fail closed). Those rules belong to pairs with a `browser` step or a view that
    is not served.
  - `public static String ReportValues.facetValue(String key, String value)`: the value for
    `accessManagement`, `dataUse` and `dataUseModifiers`; else the first 12 hex characters of
    the SHA-256 of the value.

- [ ] **Step 1: Write the failing tests.** `ParityComparisonTest` (with a fake `RuleContext`):
  `sameWhenAllComparedFieldsAgree`; `differentIdsListOnlyEsAndOnlyTyped`;
  `orderDifferenceOnlyWhenOrderIsCompared`; `extraNonPublicIdsAreExpectedWithTheRule`;
  `extraIdsWithoutAGrantStayDifferent`; `hitCapExplainsTotal10000VersusMore`;
  `hitCapDoesNotExplainTotal9000Versus9001`; `cardinalityMustBeEqualBelowThreshold`;
  `refusedWithRuleIsRefused`; `refusedWithoutRuleIsDifferent`; `bothEmptyIsEmpty`;
  `unbuiltRuleExplainsNothing` (`case-sort` → `DIFFERENT`). `ReportValuesTest`:
  `allowedKeyShowsValue`, `otherKeyShowsHash` (`dac`, `Broad DAC` → 12 hex characters, not the
  name). `ParityRuleDAOTest`: one test per `RuleContext` method with rows that the test inserts.
- [ ] **Step 2:** Run `./mvnw -q test -Dtest='ParityComparisonTest,ReportValuesTest,ParityRuleDAOTest'`.
  Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run the tests again. Expected: PASS.
- [ ] **Step 5: Commit** `[DT-3856][risk=low] Compare the two sides and check the named rules`

### Task 7: The replay service

**Files:**
- Create: `src/main/java/.../service/SearchParityReplayService.java`
- Create: `.../service/search/parity/ReplayRequest.java`, `ReplayReport.java`
- Modify: `src/main/java/.../ConsentModule.java` (provider)
- Test: `src/test/java/.../service/SearchParityReplayServiceTest.java`

**Interfaces:**
- Consumes: Tasks 1–6.
- Produces:
  - `public record ReplayRequest(List<String> pairs, ParityBindings bindings)`.
  - `public record ReplayReport(String catalogVersion, Map<PairStatus, Integer> summary,
    List<PairResult> pairs)`; `catalogVersion` is the git commit from the build properties if
    present, else `"unknown"`.
  - `public ReplayReport replay(ReplayRequest request, boolean allowUserBindings)` — throws
    `BadRequestException` when `allowUserBindings` is false and `bindings.hasUserBindings()`, or
    when no pair matches `pairs` (Review Focus 3). A `pairs` entry ending in `*` matches by
    prefix; absent or empty means all pairs.
  - Constructor `SearchParityReplayService(ElasticSearchService es, TypedSearchService typed,
    DashboardSearchService esDashboards, DashboardSearchService pgDashboards, RuleContext
    rules)`. `ConsentModule` provides it with `new ElasticSearchDashboardSearchService(es)` and
    `new PostgresDashboardSearchService(jdbi, visibleDatasetService)`, both always, whatever the
    dashboard provider setting is.
- Steps for each pair: design section 5.3, in order. Log one `INFO` line at the start (pair
  count) and one at the end (duration and summary). Log no body, no search text, no user value.

- [ ] **Step 1: Write the failing tests** (Mockito mocks of the four services, a fake
  `RuleContext`): `browserPairIsNotAvailable`; `status501IsNotAvailableWithMessage`;
  `status404GoesToComparisonAsRefused`; `timeoutIsErrorAndTheReplayContinues` (Review Focus 4:
  the first pair throws 504, the second pair is `SAME`); `missingBindingIsNotBoundAndNotSent`
  (verify no call to either side); `userBindingsRefusedUnlessAllowed`;
  `filterWithNoMatchIsBadRequest`; `prefixFilterSelectsPairs`; `dashboardPairCallsBothProviders`;
  `summaryCountsEachStatus`.
- [ ] **Step 2:** Run `./mvnw -q test -Dtest=SearchParityReplayServiceTest`. Expected: FAIL.
- [ ] **Step 3:** Implement the service and the provider.
- [ ] **Step 4:** Run the tests again. Expected: PASS.
- [ ] **Step 5: Commit** `[DT-3856][risk=low] Replay the search pairs one at a time`

### Task 8: The admin endpoint

**Files:**
- Create: `src/main/java/.../resources/SearchParityReplayResource.java`
  (`@Path("api/dataset/search/parity-replay")`, `@POST`, `@RolesAllowed(ADMIN)`, JSON in and
  out)
- Modify: `src/main/java/.../ConsentApplication.java` (register the resource beside the others)
- Modify: `src/main/resources/assets/api-docs.yaml` (the path, the request, the report, 400)
- Test: `src/test/java/.../resources/SearchParityReplayResourceTest.java`

**Interfaces:**
- Consumes: `SearchParityReplayService.replay(request, false)` (Task 7).
- Produces: `POST /api/dataset/search/parity-replay` → 200 with `ReplayReport`; 400 for user
  bindings, a duplicate binding value or no matching pair.

- [ ] **Step 1: Write the failing tests:** `adminGetsTheReport`; `userBindingsGive400`
  (`{"bindings":{"userIds":{"31":1}}}`); `callsTheServiceWithoutUserBindings` (verify
  `allowUserBindings == false`); `errorMessageHoldsNoBindingValue` (an email in the request is
  not in the 400 body). The `ADMIN` check is the `@RolesAllowed` annotation; assert it with
  reflection as other resource tests do.
- [ ] **Step 2:** Run `./mvnw -q test -Dtest=SearchParityReplayResourceTest`. Expected: FAIL.
- [ ] **Step 3:** Implement the resource; register it; document it in `api-docs.yaml`.
- [ ] **Step 4:** Run the test again, and `./mvnw -q test -Dtest=OpenApiTest` if the repository
  has a test that validates `api-docs.yaml`. Expected: PASS.
- [ ] **Step 5: Commit** `[DT-3856][risk=low] Add the admin parity replay endpoint`

### Task 9: Run the replay against the corpus

**Files:**
- Create: `src/test/java/.../integration/SearchParityReplayCorpusTest.java` (extends
  `ElasticSearchContainerTests`, so it has the `elasticsearch` tag; it gets a `Jdbi` for the
  PostgreSQL test container in the same way as `DAOTestHelper`)
- Create: `src/test/resources/fixtures/search-pairs-corpus.json` (catalog value → corpus key,
  for each kind of binding)
- Modify: `src/test/java/.../searchcorpus/SearchCorpusCore.java` (add the users, DACs, studies
  and datasets that the catalog users and scopes need, if the corpus has no row of that shape)

**Interfaces:**
- Consumes: `SearchCorpusLoader.load` → `LoadedCorpus`; `ElasticSearchService
  .reindexIndexedDatasets`; `SearchParityReplayService.replay(request, true)`.

- [ ] **Step 1: Write the test** `replayHasNoUnexplainedDifference`: load the corpus; reindex
  the published set; build `ParityBindings` from the fixture and `LoadedCorpus`; replay all
  pairs; print the summary; assert that no pair is `DIFFERENT`, `EMPTY`, `ERROR` or
  `NOT_BOUND`, and that at least one pair is `SAME` or `EXPECTED_CHANGE` for each `datasets` pair
  file and for `dashboards.json`. Also `everyCatalogValueHasACorpusKey`.
- [ ] **Step 2:** Run `./mvnw -q test -Dtest=SearchParityReplayCorpusTest -DexcludedTestGroups=`.
  Expected: FAIL (bindings or corpus rows missing, or real differences).
- [ ] **Step 3:** Add the fixture and the corpus rows. For each remaining `DIFFERENT` pair:
  fix the code, or, if it is a text difference, record a `changes` entry with a rule and ask the
  team in the PR. Do not add a rule to make the test pass.
- [ ] **Step 4:** Run the test again. Expected: PASS. Copy the printed summary into the PR.
- [ ] **Step 5:** Run `./mvnw -q test -Dtest='SearchCorpus*Test,SearchPairCatalogTest'`.
  Expected: PASS (the corpus changes break no other test).
- [ ] **Step 6: Commit** `[DT-3856][risk=no] Replay the search pairs against the synthetic corpus`

### Task 10: Text search cases

**Files:**
- Modify: `src/test/java/.../searchcorpus/SearchCorpusCore.java` (five datasets, one for each
  case of the DT-3856 comment of 2026-12-16)
- Modify: `src/main/resources/search-pairs/datasets-tab.json` (five pairs, `compare: ["ids"]`)
- Modify: `src/test/resources/fixtures/search-pairs-corpus.json`

**Values:** a value with 16,400 words; a value where `kidney` occurs 300 times, with the phrase
`kidney cortex` after the 256th time; a word of 2,100 bytes in the search text and one in a
value between two words of a phrase (PostgreSQL skips a word over 2,047 bytes, 2,046 on 18.6);
the value `1e3cell count` searched with `1e3 cell`; the
values `Jose` and `José`, each searched with both spellings.

- [ ] **Step 1:** Add the rows and the pairs. The ES body uses the `multi_match` of the Datasets
  tab (`datasets-tab.json`, pair `search-identifier`) with the text of the case.
- [ ] **Step 2:** Run `./mvnw -q test -Dtest='SearchPairCatalogTest,SearchCorpus*Test'` and the
  corpus test of Task 9. Expected: PASS, with the five pairs `not-available` (`Search text not
  available`). After the stack merges a `develop` that serves search text (#3544, #3545), these
  pairs are compared.
- [ ] **Step 3:** Measure the real values in one environment with a read-only query that returns
  only numbers: for each searchable field of `dataset_search_document`, the largest length in
  characters and the largest word count. Put the numbers in the PR. Do not commit the query
  output.
- [ ] **Step 4: Commit** `[DT-3856][risk=no] Add the text search cases to the parity replay`
