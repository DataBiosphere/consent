# Search Parity Replay — Design

Ticket: [DT-3856](https://broadworkbench.atlassian.net/browse/DT-3856) (backlog ID Q3, epic
[DT-4500](https://broadworkbench.atlassian.net/browse/DT-4500))

**Status: approved (2026-12-18).** "Design" refers to
[`elasticsearch-to-postgresql-plan.md`](elasticsearch-to-postgresql-plan.md). "Contract" refers to
[`typed-search-contract.md`](typed-search-contract.md). "Catalog" refers to the search pair catalog
of DT-4513 (`fixtures/search-pairs/`, with its `README.md`).

## 1. Purpose

The team must show that the typed search (`POST /api/search`) and the PostgreSQL dashboards give
the same results as Elasticsearch (ES) before users read from PostgreSQL. Design section 9.4 ("Real
data") selects a replay of fixed query pairs: each pair is one raw ES request that a caller sends
today and its typed equivalent. An admin operation sends both sides and records the differences
in IDs and counts, without document content.

This ticket builds that operation and makes it pass against the synthetic corpus of DT-4509. The
replay in each deployed environment is part of
[DT-4544](https://broadworkbench.atlassian.net/browse/DT-4544) (O2). DT-4544 runs the same
operation, so this ticket must give an operation that is safe to run in production.

## 2. Goals, non-goals and anti-goals

**Goals**

- An admin-only endpoint that replays the catalog and returns one result for each pair.
- A pair whose typed side the server serves today (the `datasets` view without search text, and
  the dashboards) runs and passes against the corpus.
- The endpoint runs as a synthetic caller for each pair. It does not use the session or the
  account of a real user.
- An integration test that loads the corpus into PostgreSQL and ES, runs the replay, and fails on
  a difference that has no recorded decision.
- A record of each accepted text difference, and a fix or a specific decision for every other
  difference (ticket text).
- The text search cases of the DT-3856 comment of 2026-12-16 (section 7).

**Non-goals**

- The replay in deployed environments, and the switch criteria. Those are DT-4544.
- A shadow mode that sends each live user request to both systems. Design section 9.4 removed it:
  no translator from raw ES JSON to a typed request exists.
- The serving of the `studies`, `assets` and `counts` views, and text search in the views
  (DT-4732). This ticket reports those pairs as "not available" until they are served.
- The `browser` step (duos-ui logic at commit `c2a5154a`). All 32 pairs with a `browser` step
  use the `assets` or `counts` view, which the server does not serve yet. The step is built when
  the `assets` view is served. Until then, the replay reports those pairs as `not-available`,
  even if the server serves the view, and never compares them without the step (selected by
  Gregory Rushton, 2026-12-18).
- The publication check and the search table check. They exist (`/index/publication-check`) or
  have their own tickets.

**Anti-goals** (a failure, even if the replay works)

- The report, a log line or an error message shows document content, search text, an email
  address or a name.
- A non-admin can start a replay, or can make the server run a query as another user.
- A replay changes data, or puts a load on production that users notice.
- The replay passes because it compares less than the catalog asks for (for example, it skips the
  `browser` step or the tie-break rules).

## 3. Constraints

- **Security Impact Description** (DT-3856, approved 2026-12-18): admin role only; the report
  holds only IDs, counts and buckets; no search text and no caller identity in plain text in logs;
  no new credential or role.
- **Repository rules** (`AGENTS.md`): `Resource -> Service -> DAO` layers; update
  `src/main/resources/assets/api-docs.yaml`; synthetic test data only; no `lenient()` stubs.
- **The catalog README is the specification of the comparison.** It fixes the tie-breaks, the
  sort that the replay adds to an ES body, the `browser` step, `changes`, `eachSort`, and how a
  `studies` pair reads study IDs: from the keys of the `studies` buckets, and on the study page
  from the `study_details` (`top_hits`) aggregation.
- **Current server state** (2026-12-18, `develop` at `d754f1944`):
  - `TypedSearchService.dispatch` serves only the `datasets` view and refuses a request with
    search text (`searchNotAvailable`). Later, `develop` serves search text in the `datasets`
    view (#3544, #3545). After the stack merges that `develop`, the search-text pairs are
    compared, not `not-available`.
  - The two ES routes (`/api/dataset/search/index` and `.../v2`) do not use the caller.
  - `ElasticSearchService.searchDatasets` (the v1 route) returns only the `_source` of each hit,
    without `hits.total` and aggregations. 37 of the 50 catalog requests are v2 bodies, whose
    total, facets and study IDs need the aggregations.
  - `TypedSearchService.search` takes a `User` and builds the caller with `SearchCaller.of(user)`.
    `SearchCaller.userId` must not be null. `VisibleDatasetService` uses the caller's `userId` and
    email in each visibility query: creator and custodian of a study that is not public, the
    dataset creator grant, and the submitted DAR grant.
  - Both "not served" cases are `TypedSearchException` with status 501. Other refusals are 400,
    403, 404 and 504.
  - `TypedSearchAuthorizationService.authorize` takes a `SearchCaller`. Only the `studyId`,
    `datasetIds` and `datasetIdentifiers` scopes read the database, and they read visibility
    rules, not the user account.
  - Both `ElasticSearchDashboardSearchService` and `PostgresDashboardSearchService` implement
    `DashboardSearchService`, which takes a `User`.
- **Catalog size:** 79 pairs before `eachSort` expansion: 26 `datasets`, 13 `studies`, 29
  `assets`, 4 `counts`, 7 dashboard. 32 pairs have a `browser` step. 5 ES bodies have a
  `multi_match` (search text).
- **The ES clusters stop before the renewal in February 2027.** DT-4544 needs this operation in
  January.

## 4. Approaches

### 4.1 The caller context

| Option | Description | Trade-off |
| --- | --- | --- |
| A. Binding file of real users | For each environment, an admin names the real user for each catalog user. | Easy to review, but the replay uses the access of real people, and someone must keep the file current. |
| B. Automatic choice of real users | The tool selects real users with the correct roles. | No setup, but code selects whose access is used. Hard to audit. |
| **C. Synthetic callers (selected)** | The tool builds each caller in memory from the `user` of the pair. A small map gives the real DAC, dataset, study and institution IDs of the environment. | No real account is used. Agrees with the Security Impact Description. Needs a map for each environment. |

Selected by Gregory Rushton, 2026-12-18.

### 4.2 Where the tool lives

| Option | Description | Trade-off |
| --- | --- | --- |
| **1. Admin endpoint in the main code (selected)** | An `ADMIN` route. The catalog and its reader move to `src/main`. An integration test runs the service against the corpus. | More code in `src/main` and an API change, but DT-4544 uses it directly. |
| 2. Test harness only | The comparison runs only as an integration test. | Smaller, but DT-4544 must build the admin operation and move the code. The ticket asks for an admin-only tool. |
| 3. Script against the deployed API | A script calls the two endpoints over HTTP with a token. | Not possible with option C: the typed endpoint takes the caller from the token. |

Selected by Gregory Rushton, 2026-12-18.

## 5. Design

### 5.1 Endpoint

`POST /api/dataset/search/parity-replay`, `@RolesAllowed(ADMIN)`, in `DatasetResource` beside
`/index/publication-check`. It is read-only.

Request body:

```json
{
  "pairs": ["manage-dac", "datasets-tab-*"],
  "bindings": {
    "dacIds": {"3": 12, "8": 15},
    "institutionIds": {"7": 40},
    "datasetIds": {"101": 9001, "105": 9002},
    "datasetIdentifiers": {"DUOS-000101": "DUOS-009001"},
    "studyIds": {"7": 300}
  }
}
```

- `pairs` (optional): pair IDs or ID prefixes with `*`. Absent means every pair. An admin can run
  the catalog in parts, so that one call stays short (my call; see section 9).
- `bindings`: catalog value → real value. The keys are the values that the catalog uses today
  (section 3, "Catalog size", and the `user`, `scope` and ES `body` of each pair).
- The endpoint does not accept `userIds` or `emails` bindings, and refuses a request with them
  (400). A bound user ID gives the typed side the visibility of that user, which is option A.
  Thus a pair that needs a user ID or an email is `not-bound` in a deployed environment
  (selected by Gregory Rushton, 2026-12-18). DT-4544 can add dedicated test accounts later; that
  change needs its own review.
- The service method accepts `userIds` and `emails` bindings, for the corpus test only
  (section 6), where every user is synthetic.

The service applies the bindings to both sides of the pair: the ES body, the typed request, the
synthetic caller and the dashboard arguments. A pair that needs a value with no binding gets the
status `not-bound`. The service does not send it.

### 5.2 Synthetic caller

For each pair, the service builds:

- a `SearchCaller` from `user.roles`, `user.dacIds` (bound), `user.chairDacIds` (bound),
  `user.userId` (bound) and `user.institutionId` (bound), for the typed side;
- an in-memory `User` with the same values and email, for a dashboard pair.

The service does not load the user from the database and does not write it.

The `userId` and email of the caller change more than `ownedByMe` and the dashboards: the
visibility rules also use them (section 3). Thus a bound `userId` gives the typed side the
visibility of that user. Section 10, question 2, decides which IDs the replay can use.

For a pair with no `userId`, the caller gets the ID `0` and no email. No user has the ID `0`, so
no creator, custodian or DAR grant applies (my call).

The ES side runs with no caller, as the ES routes do today.

### 5.3 Steps for each pair

1. Expand `eachSort` (as `SearchPairs.pairs()` does today).
2. If the pair has a `browser` step, the status is `not-available` (`browser step`), until the
   step is built (section 2, non-goals). This check comes before any call, so the replay sends
   no query whose result it would discard, and an ES failure cannot hide the status.
3. Apply the bindings. If one is missing, the status is `not-bound`.
4. Send the typed request to `TypedSearchService` as the synthetic caller. Add a `search`
   overload that takes a `SearchCaller` in place of a `User`, and use it only from the replay. Or
   call the `PostgresDashboardSearchService` method for a dashboard pair.
   - A `TypedSearchException` with status 501 gives `not-available`, with the message (for
     example, `View not available: studies`). The service does not keep its own list, so a pair
     runs as soon as its view is served. ES gets no request.
   - A 404 from `authorize` is a typed result, `refused`, which a `changes` entry can match.
   - Any other status (400, 403, 500, 504) is `error`, and ES gets no request.
5. Send the ES body to ES with the tie-break sort that the catalog README requires, and read the
   whole response: hits, `hits.total` (with its `relation`) and aggregations. Add a method to
   `ElasticSearchService` that returns the raw response and has no `_validate/query` step, for v1
   and v2 bodies. Do not use `searchDatasets`, which drops the total and the aggregations. A
   response with `timed_out` true or a `_shards.failed` count above 0 holds only part of the
   result: the status is `error`. For a dashboard pair, call the
   `ElasticSearchDashboardSearchService` method.
7. Compare each field in `compare`.
8. If a difference agrees with a `changes` entry, the status is `expected-change`, with the
   `status` of the entry (`decided` or `proposed`). Any other difference is `different`. How a
   difference "agrees" with an entry is section 10, question 1.
9. If both sides return no rows and zero counts, the status is `empty`. An `empty` pair compared
   nothing, so it is not a pass (my call). In the corpus test, `empty` fails: the corpus must give
   each pair rows.

### 5.4 Comparison

| `compare` | What is compared |
| --- | --- |
| `ids` | The set of dataset IDs, study IDs or asset keys. |
| `order` | The order of the IDs, after the tie-breaks of the README. |
| `total` | The total of the view. |
| `facets` | The value and count of each bucket of each facet key. For an option pair, only the set of values of each key. |
| `totals` | Each total of the `counts` view. |
| `counts` | Each number that the dashboard method returns. |

### 5.5 Report

```json
{
  "catalogVersion": "<git commit of the catalog>",
  "summary": {"same": 20, "different": 1, "expected-change": 9, "refused": 0, "empty": 0, "not-available": 52, "not-bound": 0, "error": 0},
  "pairs": [
    {
      "id": "manage-dac",
      "status": "different",
      "differences": [
        {"field": "ids", "onlyEs": [9001], "onlyTyped": []},
        {"field": "total", "es": 12, "typed": 11}
      ]
    }
  ]
}
```

- The report holds pair IDs, statuses, IDs, counts, facet keys and bucket values. It does not
  hold document content, search text, emails or names.
- A facet bucket value can be text (for example, a data use term or a study name). The report
  shows bucket values only for facet keys on an allow list in the replay code; for another key
  it shows a hash of the value. The registry has no such mark today. The first list holds only
  keys with fixed values (for example, access management and data use codes). The PR lists the
  keys for review (my call).
- An exception in one pair gives the status `error` with the exception class only. The replay
  continues with the next pair.

### 5.6 Load

- The service sends one pair at a time, with no parallel requests.
- Each typed request keeps its own time budget (contract: 30 seconds).
- The service logs the start, the end, the duration and the summary counts at `INFO`. It logs no
  request body.

### 5.7 Catalog location

- Move `fixtures/search-pairs/*.json` and `README.md` to `src/main/resources/search-pairs/`.
- Move `SearchPairs` to `src/main` (package `org.broadinstitute.consent.http.service.search`),
  as a reader that the service uses.
- `SearchPairCatalogTest` stays in `src/test` and reads the new location.

## 6. Test against the corpus

- A new integration test, tagged `elasticsearch` (CI excludes that tag today, as for the other ES
  tests), with `ElasticSearchTestCluster` and the PostgreSQL test database.
- Load the corpus with `SearchCorpusLoader.load`. `LoadedCorpus` gives the database IDs.
- Fill ES from the published set with `ElasticSearchService.reindexIndexedDatasets` (DT-4540).
- Build `bindings` from a fixed file that maps each catalog value to a corpus key, and from
  `LoadedCorpus`. If the corpus has no user, DAC or dataset with the shape that a catalog user
  needs, add it to the corpus.
- Run the replay for all pairs. The test fails on `different`, `empty`, `error` or `not-bound`.
  It passes with `same`, `expected-change` and `not-available`. A `refused` result passes only
  when a `changes` entry of the pair expects it.
- The test prints the summary, so that the PR shows how many pairs are `not-available`.

Done for this ticket: the test passes, and no pair is `different` without a record (section 8).

## 7. Text search cases

The comment on DT-3856 of 2026-12-16 lists five cases where the PostgreSQL text match can differ
from ES: a very long value, a word used more than 255 times, a word of 2,047 bytes or more, a
word that starts like a number in scientific notation (`1e3cell`), and accents (`Jose` and
`José`).

- Add corpus datasets with these values, and a pair for each case, with `compare: ["ids"]`.
- Until DT-4732 is done, these pairs are `not-available`.
- Measure the length of real field values (the longest value and the largest word count of each
  searchable field) in one environment, with a read-only query and no content in the output. If no
  value comes near the limits, the first three cases need no more work (comment of 2026-12-16).
  Record the measurement in the PR.

## 8. Record of differences

### 8.1 Named rules for expected changes

Each `changes` entry gets a `rule` field with one name from the list below (selected by Gregory
Rushton, 2026-12-18). The replay checks the condition of the rule against the data. A difference
is `expected-change` only when the condition holds for each different ID or count. A difference
that no rule of the pair explains is `different`.

| Rule | Entries | Condition that the replay checks |
| --- | --- | --- |
| `non-public-grant` | 48 | Each ID that only the typed side returns belongs to a study that is not public, and the caller sees it only by a grant that the typed search applies in the view and scope of the request (`AuthorizedSearch.rulesFor`): creator or custodian of the study, creator of the dataset (`datasets` view), or a submitted DAR (dataset scope with the `dataUse` projection). Each count difference is within the bound below. |
| `custodian-owner` | 11 | Each ID or count that only the typed side has comes from a study where the caller is a data custodian or the creator, or from a dataset that the caller created. The study can be public. Each count difference is within the bound below. |
| `refused-404` | 8 | The typed side is `refused`. The target is a study that is not public, or a dataset of one, and no grant of the caller applies. |
| `es-hit-cap` | 14 | The ES total is 10,000 with `relation: gte` (a lower bound), and the typed total is 10,000 or more. An exact ES total of 10,000 (`relation: eq`) is not capped. |
| `es-bucket-cap` | 35 | ES read exactly 10,000 study buckets, and each extra typed ID, row, option or count comes from a study after the first 10,000. The replay builds this rule only for the `studies` view, where it has the study IDs. A dashboard count or an option list has no study IDs, so the rule explains nothing there, and the difference stays `different`. |
| `es-cardinality` | 23 | The ES count comes from a `cardinality` aggregation, and the difference is within its precision. Below the precision threshold, the counts must be equal. |
| `facet-value-cap` | 9 | The facet has 10,000 values on the typed side, and the missing values are after the 10,000th. |
| `case-sort` | 11 | The two orders are the same after a sort without regard to case. |
| `empty-sort-key` | 11 | The two orders are the same after the rows without a value move to the same end. |
| `nameless-study` | 4 | Each extra typed study has no name and is at the end. |
| `es-ignores-sort` | 5 | `ids` and `total` agree. The replay checks that the typed rows are in the order of the sort key, and does not compare `order`. |
| `label-sort` | 2 | The two orders are the same after the replay sorts both by the stored value. |
| `page-sort` | 1 | The typed page holds the first rows of the whole sorted set. The ES page holds the same rows as the browser sorted them. |
| `whole-value-filter` | 5 | The typed IDs are a subset of the ES IDs. Each extra ES ID matches the filter value only as words inside a longer value. |
| `partial-asset-filter` | 7 | The ES IDs are a subset of the typed IDs. Each extra typed row holds the filter value as part of a longer value. |
| `biospecimen-range` | 1 | Each extra ES row has no post-mortem interval or no collection date. |

**The count bound of `non-public-grant` and `custodian-owner`.** The replay first checks that the
same rule explains each ID difference of the pair. E is the set of extra typed rows that the rule
accepts. A total difference must equal |E|. Each facet bucket must rise by 0 to |E| on the typed
side. For a facet key with one value for each row, the rises of all buckets must sum to at most
|E|, and no bucket can be only on the ES side. The submission count must match exactly. The
replay does not check that each rise comes from the values of the rows in E. This bound can
accept a rise in the wrong bucket when the totals agree (a known gap).

The "Entries" column counts the entries in the catalog of 2026-12-18. The builder can merge or
split rules if the condition stays as strict. A new rule needs approval in its PR.

- Each accepted text difference becomes a `changes` entry on its pair, with `source`, the
  difference and `status`. This keeps the record in the catalog, where the replay reads it.
- A difference in filters, counts or facets is not an accepted text difference (design section
  9.4). It needs a fix or a decision from the team, recorded in the same way.

## 9. Calls I made (check these)

- `pairs` filter on the request, so that an admin can keep each call short. An asynchronous job
  is not in scope.
- The route path `/api/dataset/search/parity-replay`.
- Hashes for facet bucket values that are not marked safe to show.
- The `not-available` status comes from the dispatch exception, not from a list in the replay.
- The new integration test uses the `elasticsearch` tag, so CI does not run it.
- A pair with no `userId` runs as the user ID `0`, with no email.
- A 404 is the result `refused`. Only status 501 is `not-available`.
- A pair with no rows and zero counts on both sides is `empty`, and is not a pass.
- A new `ElasticSearchService` method returns the raw ES response for the replay.
- A `TypedSearchService.search` overload takes a `SearchCaller`.
- Values in the catalog that are not IDs (DAC names, institution names, tags, library names,
  search texts, asset filter values) are not bound. In a deployed environment such a pair can
  be `empty`, and DT-4544 decides what to do with it.

## 10. Open questions

1. ~~How does the replay decide that a difference agrees with a `changes` entry?~~ Named rules,
   section 8.1.
2. ~~Which user IDs and emails can a synthetic caller carry in a deployed environment?~~ None.
   Pairs that need them are `not-bound` (section 5.1).
3. ~~Does this ticket build the `browser` step now?~~ No (section 2, non-goals).

## 11. Left to the builder

- The Java types of the request, the report and the bindings.
- How to split the work into PRs. A possible order: move the catalog and add the `rule` fields;
  the raw ES method and the `SearchCaller` overload; the comparison and the rules with unit
  tests; the endpoint; the integration test; the text search cases.
- The corpus keys for each catalog value.
