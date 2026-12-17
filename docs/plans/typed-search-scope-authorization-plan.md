# Typed Search Scope Authorization Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** `POST /api/search` answers 404 for a DAC, study or dataset that the caller cannot see, and gives each reader the visibility rules of the request.

**Architecture:** A new `TypedSearchAuthorizationService` runs after the parser and before `dispatch`. It checks the targets of the scope and returns an `AuthorizedSearch`. A reader gets its `VisibleDatasetRules` from that object only, so the rules of all scopes are in one class.

**Tech Stack:** Java, Guice, JDBI, PostgreSQL, JUnit 5, Mockito, Testcontainers.

**Ticket:** [DT-4515](https://broadworkbench.atlassian.net/browse/DT-4515) (epic [DT-4500](https://broadworkbench.atlassian.net/browse/DT-4500))

**Spec:** [`typed-search-contract.md`](typed-search-contract.md), sections 3 and 9. Also [`typed-search-datasets-registry.md`](typed-search-datasets-registry.md) section 3, [`typed-search-studies.md`](typed-search-studies.md) section 4, and [`typed-search-examples-open-questions.md`](typed-search-examples-open-questions.md) sections 1 and 3.

## What exists and what is missing

| Check | State |
| --- | --- |
| Scope format and the scopes of each view (400) | Done: `TypedSearchScopes.parse` |
| Roles that can use `ownedByMe` and `dacIds` (403) | Done: `TypedSearchScopes.requirePermitted` |
| DAC ids, study id, dataset ids, dataset identifiers (404) | **Missing** |
| Map from scope, view and projection to `VisibleDatasetRules` | **Missing** |
| `memberGrant` and `submittedDarGrant` | The query supports them. No production code turns them on. |

## Global Constraints

- The order of the checks is 400 or 403 from the parser, then 404 for a target, then 501 for a view with no reader.
- The 404 message is `Not found: <scope key>`, for example `Not found: datasetIds`. It names no id. A hidden target and a missing target get the same body.
- One target that fails gives 404 for the whole request. The server does not drop it.
- Log the exception class, the view and the scope kind only. Do not log an exception message.
- Until product approves DT-4503, use the rules of the contract. Keep each rule in `AuthorizedSearch.rulesFor`.
- Each PR is a draft with fewer than 500 changed lines, tests included.
- Use synthetic test data. Do not use Mockito `lenient()`.
- Run `./mvnw spotless:apply` before each commit.
- Work in a plain sibling worktree, for example `git worktree add -b <branch> ../consent-dt-4515 origin/develop` from the main checkout. In a worktree, add `-Dmaven.gitcommitid.skip=true` to each `./mvnw test` command. Without it the compile step fails, because the git plugin of Maven cannot read a worktree.
- Before each PR, run `git diff --shortstat <base>`. If the total is 500 lines or more, split the PR.

## Decisions

1. **Study scope: a new SQL check on the live tables.** `VisibleDatasetDAO.findVisibleDatasetIds` returns published datasets only. It cannot tell a visible study without datasets (200, no rows) from a missing study (404). `DatasetService.studyPageAccess` has similar rules, but it loads the full study and has no dataset creator grant.
2. **Study grants read live datasets, published or not.** A Member of the DAC of an unpublished dataset gets 200 with no rows, not 404. This agrees with `studyPageAccess`.
3. **Dataset scopes: an unpublished dataset gets 404, for an Admin also.** Only a dataset with a row in `dataset_search_document` is visible. This is the behavior that [DT-4729](https://broadworkbench.atlassian.net/browse/DT-4729) describes. This plan does not change it. Sections 3 and 9 of the contract now say that an Admin gets 404 only for a target that does not exist. Task 5 corrects them.
4. **Identifiers match the canonical form without regard to case.** `duos-000101` matches. `DUOS-101`, `DUOS-M-000101` and a number that is too large get 404.
5. **Branded libraries.** `rulesFor` supports the full library and `myinstitution`. Each other brand first got 501 `Library not available: <key>`. `SearchLibraries` now gives every duos-ui brand its study tags, dataset tags, institution names or open access rule, so no library key gets 501.

## Out of scope

- **Institution scope.** The ticket names one, but the request has none (contract section 3). `SigningOfficialDashboardResource` already requires the Signing Official role and reads the institution of the user.
- **Readers, the 30-second budget and the 504.** DT-4530, DT-4533 and DT-4534 own these. The target check must run inside the budget when DT-4530 adds it.
- **Row classes.** The reader must still give each row its `DatasetRowClass` (registry section 3, "Rows with limited fields").
- **The "has a study" rule** of the library and owned scopes. `VisibleDatasetRules` has no such rule, so each reader applies it.

## Review Focus

Each line has a test in the task that the parentheses name.

1. A request repeats an id, `[101, 101]`: it passes. A count of the sent ids must not cause a 404. (Task 4)
2. An identifier is not canonical or is too large: 404, not 500. (Task 1)
3. The database fails during the target check: 500 `Search failed`, with no SQL text. (Task 5)
4. A dataset has no DAC, as after a conversion to external: a Member gets no grant from it. (Task 1)
5. An Admin sends a DAC id that does not exist: the check passes, with no rows. An Admin who sends a missing study or dataset gets 404. (Tasks 3 and 4)

## File Structure

| File | Change |
| --- | --- |
| `db/VisibleDatasetDAO.java` | Add the study check and the alias lookup |
| `service/VisibleDatasetService.java` | Add `isStudyVisible` and `findDatasetIdsByIdentifier` |
| `service/search/AuthorizedSearch.java` | New: an authorized request and its rules |
| `service/search/TypedSearchException.java` | Add `notFound` and `libraryNotAvailable` (removed later; see decision 5) |
| `service/TypedSearchAuthorizationService.java` | New: the target checks |
| `service/TypedSearchService.java`, `ConsentModule.java` | Call the check before `dispatch` |
| `assets/paths/typedSearch.yaml`, `docs/plans/typed-search-contract.md` | Add the 404 and the decisions |

Java paths start at `src/main/java/org/broadinstitute/consent/http/`. Test paths start at `src/test/java/org/broadinstitute/consent/http/`.

**Pull requests:** six stacked PRs: this plan, then one for each task. The title form is `[DT-4515][risk=low] ... (2/6)`. The check is not connected until Task 5, so each earlier PR changes no response.

**Before Task 2:** agree on `AuthorizedSearch` with the assignee of DT-4533, DT-4534 and DT-4539. Those tickets are in progress and need the same input for `dispatch`.

---

### Task 1: Look up a visible study and dataset identifiers

**Files:**
- Modify: `db/VisibleDatasetDAO.java`, `service/VisibleDatasetService.java`
- Test: `service/VisibleDatasetServiceTest.java`

**Interfaces:**
- Consumes: `AssetIdentifier.parse(String)`, `SearchCaller`
- Produces, in `VisibleDatasetService`:
  - `boolean isStudyVisible(SearchCaller caller, int studyId, boolean datasetCreatorGrant)`
  - `Map<String, Integer> findDatasetIdsByIdentifier(Collection<String> identifiers)`. The keys are the identifiers as sent. An identifier with no dataset is absent.

- [ ] **Step 1: Write the failing study tests.** Add this helper and these tests. The other helpers exist in the class. Import `assertTrue`, `assertFalse`, `Locale`, `Map` and the `Dataset` model. The class already imports `VisibleDatasetRules.Datasets`, which is a different type.

```java
private boolean studyVisible(User user, Integer studyId, boolean datasetCreatorGrant) {
  return service.isStudyVisible(
      SearchCaller.of(userDAO.findUserById(user.getUserId())), studyId, datasetCreatorGrant);
}

@Test
void testAPublicStudyWithoutDatasetsIsVisibleAndAMissingStudyIsNot() {
  User admin = createUserWithRole(UserRoles.ADMIN.getRoleId());
  assertTrue(studyVisible(createUser(), study(true), false));
  assertFalse(studyVisible(admin, Integer.MAX_VALUE, true));
}

@Test
void testAPrivateStudyIsVisibleToItsOwnerAndCustodianOnly() {
  User custodian = createUser();
  Integer studyId = study(false);
  studyProperty(studyId, "dataCustodianEmail", "[\" %s \"]".formatted(custodian.getEmail()));
  assertTrue(studyVisible(owner, studyId, false));
  assertTrue(studyVisible(custodian, studyId, false));
  assertFalse(studyVisible(createUser(), studyId, true));
}

@Test
void testTheDatasetCreatorGrantShowsAStudyOnlyWhenItIsOn() {
  User creator = createUser();
  Integer studyId = study(false);
  dataset(studyId, creator);
  assertTrue(studyVisible(creator, studyId, true));
  assertFalse(studyVisible(creator, studyId, false));
}

@Test
void testAMemberSeesAPrivateStudyOnlyThroughADatasetOfTheirDac() {
  Integer dacId = dac();
  User member = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dacId);
  User otherMember = createUserWithRoleInDac(UserRoles.MEMBER.getRoleId(), dac());
  Integer studyId = study(false);
  Integer datasetId = dataset(studyId, owner); // not published, and no DAC yet
  assertFalse(studyVisible(member, studyId, false));
  executeSql("UPDATE dataset SET dac_id = %d WHERE dataset_id = %d".formatted(dacId, datasetId));
  assertTrue(studyVisible(member, studyId, false));
  assertFalse(studyVisible(otherMember, studyId, false));
}
```

Also add `testAPrivilegedRoleSeesAPrivateStudyById`, with the `@EnumSource` of `testAPrivilegedRoleSeesAPrivateStudy`. It asserts `assertTrue(studyVisible(createUserWithRole(role.getRoleId()), study(false), false))`.

- [ ] **Step 2: Write the failing identifier test.**

```java
@Test
void testIdentifiersMatchTheCanonicalFormWithoutRegardToCase() {
  Integer datasetId = dataset(null, owner);
  Dataset dataset = datasetDAO.findDatasetById(datasetId);
  String identifier = dataset.getDatasetIdentifier();
  String lowerCase = identifier.toLowerCase(Locale.ROOT);

  assertEquals(
      Map.of(identifier, datasetId, lowerCase, datasetId),
      service.findDatasetIdsByIdentifier(
          List.of(
              identifier, lowerCase, "DUOS-" + dataset.getAlias(), " " + identifier,
              identifier.replace("DUOS-", "DUOS-M-"), "DUOS-9999999999", "DUOS-999999", "x")));
  assertEquals(Map.of(), service.findDatasetIdsByIdentifier(List.of("x")));
}
```

The test database is new, so `"DUOS-" + alias` has fewer than six digits and is not canonical.

- [ ] **Step 3: Run the tests.** Run `./mvnw test -Dtest=VisibleDatasetServiceTest`. Expected: a compile error, because the two methods do not exist.

- [ ] **Step 4: Add the DAO methods.**
  - `boolean isStudyVisible(@Bind("studyId") int studyId, @Bind("userId") Integer userId, @Bind("email") String email, @Bind("privileged") boolean privileged, @Bind("dacIds") List<Integer> dacIds, @Bind("datasetCreatorGrant") boolean datasetCreatorGrant)`
  - `@KeyColumn("alias") @ValueColumn("dataset_id") Map<Integer, Integer> findDatasetIdsByAlias(@Bind("aliases") List<Integer> aliases)`

  Repeat the study owner test of `findVisibleDatasetIds` (creator or custodian) in the study query, in one text block: `docs/ai/CLAUDE.md` does not allow SQL from shared `String` constants. The existing query must not change. The study query is:

```sql
SELECT EXISTS (
    SELECT 1 FROM study s
    WHERE s.study_id = :studyId
      AND (s.public_visibility IS TRUE
           OR :privileged
           OR (<study owner>)
           OR EXISTS (
               SELECT 1 FROM dataset d
               WHERE d.study_id = s.study_id
                 AND (d.dac_id = ANY(CAST(:dacIds AS int[]))
                      OR (:datasetCreatorGrant AND d.create_user_id = :userId))))
)
```

  The alias query is one batch: `SELECT CAST(alias AS int) AS alias, dataset_id FROM dataset WHERE alias = ANY(CAST(:aliases AS bigint[]))`. The output cast is necessary because `alias` is `numeric` in some deployed databases.

- [ ] **Step 5: Add the service methods.** `isStudyVisible` gets `privileged` from `UserRoles.UNRESTRICTED_VISIBILITY_ROLES` and the DACs from `caller.dacIds()`. `findDatasetIdsByIdentifier` calls `AssetIdentifier.parse(identifier.toUpperCase(Locale.ROOT))`, drops a value that throws `IllegalArgumentException`, and keeps `AssetType.DATASET` only.

- [ ] **Step 6: Run the tests.** Run `./mvnw test -Dtest=VisibleDatasetServiceTest`. Expected: PASS, with the existing tests unchanged.

- [ ] **Step 7: Commit.** Message: `[DT-4515] Look up a visible study and dataset identifiers`

---

### Task 2: Map each scope to its visibility rules

**Files:**
- Create: `service/search/AuthorizedSearch.java`
- Modify: `service/search/TypedSearchException.java`, `service/VisibleDatasetService.java`
- Test: `service/search/AuthorizedSearchTest.java`, `service/VisibleDatasetServiceTest.java`

**Interfaces:**
- Consumes: `TypedSearchRequest`, `SearchCaller`, `VisibleDatasetRules`
- Produces:
  - `public record AuthorizedSearch(TypedSearchRequest request, SearchCaller caller, Set<Integer> datasetIds)`. `datasetIds` holds the distinct targets of the two dataset scopes, and is empty for each other scope.
  - `public VisibleDatasetRules rulesFor(SearchView rowView)`. A `counts` reader calls it once with `DATASETS`, once with `STUDIES` and once with `ASSETS`. `COUNTS` throws `IllegalArgumentException`.
  - `TypedSearchException.libraryNotAvailable(String key)`: 501, `Library not available: <key>`. Removed later; see decision 5.
  - In `VisibleDatasetService`, a new overload: `public List<Integer> findVisibleDatasetIds(AuthorizedSearch search, SearchView rowView)`. It takes the rules from `search.rulesFor(rowView)`. For `DATASETS` it calls the existing `findVisibleDatasetIds(SearchCaller, VisibleDatasetRules)`. For `STUDIES` and `ASSETS` it calls `findDatasetIdsWithVisibleStudy`, because the dataset creator grant shows a dataset, but not its study or the assets of the study.

- [ ] **Step 1: Write the failing tests.** Use one parameterized test, `eachScopeGetsItsRules`, with one case for each row. The columns are the arguments of `new VisibleDatasetRules(...)`.

| Request scope | `rowView` | Projection | public | member | DAR | approved | Rules scope |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `Library(null)` | `DATASETS` | `library` | true | false | false | **true** | `FullLibrary()` |
| `Library(null)` | `STUDIES` | `library` | true | false | false | false | `FullLibrary()` |
| `Library(null)` | `ASSETS` | `row` | true | false | false | false | `FullLibrary()` |
| `Library("myinstitution")`, institution 9 | `DATASETS` | `library` | true | false | false | true | `Library(Set.of(), Set.of(), 9)` |
| `Library("myinstitution")`, no institution | `DATASETS` | `library` | true | false | false | true | `Library(Set.of(), Set.of(), null)`, which matches no dataset |
| `OwnedByMe()` | `DATASETS` | `submission` | false | false | false | false | `OwnedByCaller()` |
| `OwnedByMe()` | `STUDIES` | `submission` | false | false | false | false | `OwnedByCaller()` |
| `Dacs([3])` | `DATASETS` | `dataUse` | false | false | false | false | `Dacs(Set.of(3))` |
| `Study(42)` | `DATASETS` | `library` | true | true | false | false | `Study(42)` |
| `Study(42)` | `STUDIES` | `header` | true | true | false | false | `Study(42)` |
| `Datasets([101, 101])` | `DATASETS` | `dataUse` | true | true | **true** | false | `Datasets(Set.of(101))` |
| `Datasets([101])` | `DATASETS` | `detail` | true | true | false | false | `Datasets(Set.of(101))` |
| `DatasetIdentifiers(["DUOS-000101"])` | `DATASETS` | `dataUse` | true | true | true | false | `Datasets(Set.of(101))` |
| `DatasetIdentifiers(["DUOS-000101"])` | `DATASETS` | `detail` | true | true | false | false | `Datasets(Set.of(101))` |

  The test gives `datasetIds = Set.of(101)` for the last four rows. Add these tests:

```java
@Test
void aCountsRequestUsesTheRulesOfEachRowView() {
  // request: view COUNTS, scope Library(null), projection null
  assertTrue(search.rulesFor(SearchView.DATASETS).approvedRule());
  assertFalse(search.rulesFor(SearchView.STUDIES).approvedRule());
  assertThrows(IllegalArgumentException.class, () -> search.rulesFor(SearchView.COUNTS));
}

@Test
void aBrandedLibraryWithoutRulesFailsClosed() {
  // request: view DATASETS, scope Library("broad")
  TypedSearchException e =
      assertThrows(TypedSearchException.class, () -> search.rulesFor(SearchView.DATASETS));
  assertEquals(501, e.status());
  assertEquals("Library not available: broad", e.getMessage());
}
```

- [ ] **Step 2: Run the tests.** Run `./mvnw test -Dtest=AuthorizedSearchTest`. Expected: a compile error.
- [ ] **Step 3: Implement `rulesFor`.** Use one `switch` on the sealed `SearchScope`, with no `default`, so that a new scope does not compile without a rule. Compare the projection with `DatasetProjection.DATA_USE.projectionName()`. The Javadoc must say that only `TypedSearchAuthorizationService` makes this object in production code.
- [ ] **Step 4: Run the tests again.** Expected: PASS.
- [ ] **Step 5: Commit.** Message: `[DT-4515] Map each search scope to its visibility rules`

---

### Task 3: Check the DAC and study targets

**Files:**
- Create: `service/TypedSearchAuthorizationService.java`
- Modify: `service/search/TypedSearchException.java`
- Test: `service/TypedSearchAuthorizationServiceTest.java` (new)

**Interfaces:**
- Consumes: `isStudyVisible` of Task 1 and `AuthorizedSearch` of Task 2
- Produces:
  - `TypedSearchException.notFound(String scopeName)`: public static, 404, `Not found: <scopeName>`
  - `public TypedSearchAuthorizationService(VisibleDatasetService visibleDatasetService)`
  - `public AuthorizedSearch authorize(TypedSearchRequest request, SearchCaller caller)`

- [ ] **Step 1: Write the failing tests.** The test class extends `DAOTestHelper` and uses a real `VisibleDatasetService(jdbi)`. Parse each JSON body with `TypedSearchRequestParser(TypedSearchLimits.DEFAULT)`, so that the projection is the real default. Copy the small `study`, `dataset` and `dac` helpers from `VisibleDatasetServiceTest`. Add `assertNotFound(String scopeName, String body, User user)`, which asserts status 404 and message `"Not found: " + scopeName`.

| Test | Pass | 404 |
| --- | --- | --- |
| `aScopeWithoutTargetsPasses` | `library` null for a Researcher; `ownedByMe` for a Data Submitter | |
| `eachDacMustBeADacOfTheCaller` | Chair of A sends `[A]`; Member of A sends `[A]`; Chair of A and Member of B sends `[A, B]`; Admin sends `[2147483647]` | Chair of A sends `[A, B]`; Chair of A sends `[A, 2147483647]` |
| `aStudyMustExistAndBeVisible` | Public study without datasets, for a Researcher | Private study for a Researcher; `2147483647` for an Admin |
| `aDatasetCreatorSeesTheirDatasetsButNotTheStudy` | `datasets` view with `studyId` | `studies` view with the same `studyId` |

- [ ] **Step 2: Run the tests.** Run `./mvnw test -Dtest=TypedSearchAuthorizationServiceTest`. Expected: a compile error.
- [ ] **Step 3: Implement `authorize`.** Use one `switch` on the scope:
  - `Library`, `OwnedByMe`: no check.
  - `Dacs`: pass for an Admin, or if `caller.dacIds()` contains each id. There is no query.
  - `Study`: `isStudyVisible(caller, studyId, request.view() == SearchView.DATASETS)`.
  - `Datasets`, `DatasetIdentifiers`: always `notFound` until Task 4.
- [ ] **Step 4: Run the tests again.** Expected: PASS.
- [ ] **Step 5: Commit.** Message: `[DT-4515] Check the DAC and study targets of a typed search`

---

### Task 4: Check the dataset targets

**Files:**
- Modify: `service/TypedSearchAuthorizationService.java`
- Test: `service/TypedSearchAuthorizationServiceTest.java`

**Interfaces:**
- Consumes: `findDatasetIdsByIdentifier` of Task 1, `rulesFor` of Task 2, `authorize` of Task 3
- Produces: `authorize` for the two dataset scopes, with the distinct ids in `AuthorizedSearch.datasetIds()`

- [ ] **Step 1: Write the failing tests.** Copy the `publish` and `dar` helpers also. The names in the lists are dataset ids. "Private" is a published dataset of a study that is not public.

| Test | Pass | 404 |
| --- | --- | --- |
| `aMemberLooksUpTheDatasetsOfTheirDacInAPrivateStudy` | Member of the DAC sends `[public, private]` | Member of another DAC sends the same list |
| `eachDatasetMustExistAndBePublished` | Admin sends `[published, published]`; `datasetIds()` is `Set.of(published)` | Admin sends `[published, unpublished]`; Admin sends `[2147483647]` |
| `aSubmittedDarGrantsTheDataUseProjectionOnly` | Researcher with a submitted DAR sends `[private]` with the default projection | The same user sends `"projection":"detail"`; a user with a draft DAR; a user with a canceled DAR |
| `identifiersFollowTheRulesOfDatasetIds` | Researcher sends the lower-case identifier of a public dataset | One good and one unknown identifier; the identifier of a private dataset; `DUOS-9999999999` |

  The first test is the case that the DT-4515 comment asks for. It matches the fixtures `q6-dataset-ids-member.json` and `q6-dataset-ids-other-member.json`.

- [ ] **Step 2: Run the tests.** Run `./mvnw test -Dtest=TypedSearchAuthorizationServiceTest`. Expected: each "Pass" case fails with 404.
- [ ] **Step 3: Implement the two branches.** Get the distinct ids. Build the `AuthorizedSearch`, then call `findVisibleDatasetIds(search, SearchView.DATASETS)` of Task 2. If the result does not contain each id, the answer is 404. An identifier that is absent from the lookup also gives 404, after the same queries.
- [ ] **Step 4: Run the tests again.** Expected: PASS.
- [ ] **Step 5: Commit.** Message: `[DT-4515] Check the dataset targets of a typed search`

---

### Task 5: Run the check before dispatch

**Files:**
- Modify: `service/TypedSearchService.java`, `ConsentModule.java`, `src/main/resources/assets/paths/typedSearch.yaml`, `docs/plans/typed-search-contract.md`
- Test: `service/TypedSearchServiceTest.java`, `resources/TypedSearchResourceTest.java`

**Interfaces:**
- Consumes: `authorize` of Tasks 3 and 4
- Produces:
  - `public TypedSearchService(TypedSearchAuthorizationService authorizationService, TypedSearchConfiguration configuration)`
  - `TypedSearchResponse dispatch(AuthorizedSearch search)`, in place of `dispatch(TypedSearchRequest)`

- [ ] **Step 1: Write the failing tests.** In `TypedSearchServiceTest`, mock `TypedSearchAuthorizationService`. Change the `any(TypedSearchRequest.class)` matchers to `any(AuthorizedSearch.class)`. Add:

```java
@Test
void aRefusedTargetStopsTheRequestBeforeDispatch() {
  TypedSearchService checked = spy(service);
  when(authorizationService.authorize(any(), any()))
      .thenThrow(TypedSearchException.notFound("datasetIds"));
  TypedSearchException e = assertThrows(TypedSearchException.class, () -> checked.search(user, BODY));
  assertEquals(404, e.status());
  assertEquals("Not found: datasetIds", e.getMessage());
  verify(checked, never()).dispatch(any());
}

@Test
void aFailureOfTheTargetCheckIsAServerErrorWithAFixedMessage() {
  when(authorizationService.authorize(any(), any()))
      .thenThrow(new IllegalStateException("SELECT 'secret'"));
  TypedSearchException e = assertThrows(TypedSearchException.class, () -> service.search(user, BODY));
  assertEquals(500, e.status());
  assertEquals("Search failed", e.getMessage());
}
```

  `BODY` is the bytes of `{"view":"datasets","scope":{"datasetIds":[101]}}`. In each test that reaches `dispatch`, stub `authorize` to return a real `AuthorizedSearch`. Make the same constructor change in `TypedSearchResourceTest`. Its 501 tests need the stub also.

- [ ] **Step 2: Run the tests.** Run `./mvnw test -Dtest='TypedSearchServiceTest,TypedSearchResourceTest'`. Expected: a compile error.
- [ ] **Step 3: Connect the service.** In `TypedSearchService.search`, make the `SearchCaller` once. Call `authorize` inside the existing `try`, then `dispatch`. Add a singleton provider of `TypedSearchAuthorizationService` in `ConsentModule`, and give it to the `TypedSearchService` provider.
- [ ] **Step 4: Update the documents.**
  - `typedSearch.yaml`: add the 404 with the example `Not found: datasetIds`. Put the target check last in the order in the description. Correct the sentence that says that the server checks the request before it reads any data.
  - `typed-search-contract.md`: correct the two sentences in sections 3 and 9 that say when an Admin gets 404. A dataset that is not published also gives 404. Add decision 2 to section 3. Add the `Library not available` message to the 501 row of section 9 (removed later; see decision 5).
- [ ] **Step 5: Run the tests.** Run `./mvnw test -Dtest='TypedSearch*Test,AuthorizedSearchTest,VisibleDatasetServiceTest,ConsentModuleTest'`. Expected: PASS. Then run `./mvnw openapi-generator:generate@validate-openapi-spec`. Expected: BUILD SUCCESS.
- [ ] **Step 6: Commit.** Message: `[DT-4515] Check the targets of a typed search before dispatch`

## After the last task

1. Run the full test suite with `./mvnw test`.
2. Comment on DT-4530, DT-4533, DT-4534 and DT-4539: a reader takes `AuthorizedSearch` and calls `VisibleDatasetService.findVisibleDatasetIds(search, rowView)`, the overload that Task 2 adds. A reader does not pass `rulesFor` to `findVisibleDatasetIds(SearchCaller, VisibleDatasetRules)`: for a study or asset row, that would show a private study to a user who created only one of its datasets.
3. Comment on DT-4729: the Member grant is on, and a dataset that is not published still gives 404 for the whole request.
