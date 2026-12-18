# Search pairs

The fixed set of query pairs of the parity replay (design section 9.4, "Real data"). Each pair
matches one raw ES request that a caller of design section 3.3 sends today with its typed search
request, or, for a dashboard, with the `DashboardSearchService` method that answers it. The replay
sends both sides, as the user of the pair, and records the differences in ids and counts.

`SearchPairCatalogTest` checks the format, that each typed request is valid for its user
(`TypedSearchRequestCheck`), and that the pairs cover each caller, each dashboard method, and each
scope, projection, filter, facet, and sort of the typed search registry
(`fixtures/typed-search/registry/`).

## Format

One file for each group of callers:

```json
{
  "requests": {
    "v1-manage-dac-3": {
      "endpoint": "v1",
      "source": "pages/manage_dac/dacDatasetGrid.tsx fetchIndexedDataUse",
      "body": { "from": 0, "size": 10000, "query": { "terms": { "dacId": [3] } } }
    }
  },
  "pairs": [
    {
      "id": "manage-dac",
      "caller": "Manage DAC and DAC Profile",
      "user": { "roles": ["CHAIRPERSON"], "chairDacIds": [3], "userId": 31, "dacIds": [3] },
      "es": "v1-manage-dac-3",
      "typed": {
        "view": "datasets",
        "scope": { "dacIds": [3] },
        "projection": "dataUse",
        "page": { "offset": 0, "limit": 10000 }
      },
      "compare": ["ids"]
    }
  ]
}
```

- `requests`: `endpoint` is `v1` (`/api/dataset/search/index`), `v2` (`.../index/v2`), or
  `dashboard` (sent by `ElasticSearchDashboardSearchService`). `body` is the body that `source`
  builds: a duos-ui file at commit `c2a5154a`, or the dashboard service. A file of the folder can
  share a request between its pairs. The study page sends the study's dataset total as `size`;
  its request here uses the 10,000 limit in its place, as the typed side does.
- `user`: as in the typed search fixtures, with the ids that the ES body uses (`userId`, `email`,
  `dacIds`, `institutionId`).
- `typed` or `dashboard` (`method`, and `isChair` and `dacIds` for `getDacSearchCounts`).
- `browser` (optional): what duos-ui does with the ES response before it shows it. The asset tabs
  send the tab counts request and page, sort, and filter the rows of `assetType` in the browser.
  The tab counts take each asset total from the rows of its type after the browser applies the
  row filters (`rowFilters`). For the option corpus, `options` builds the option list of each key
  from the rows as duos-ui does (`uniqueValues`): the values without counts, sorted by text. An
  option pair compares the set of values of each facet key, not the counts or their order. With no
  filters, duos-ui sends no option corpus request (`needsOwnCorpus` is false) and builds the options
  from the tab counts rows, so those pairs use the tab counts request.
- `eachSort` (optional): the pair stands for one pair for each key, which sorts ascending by it in
  `typed` and in `browser`. Its id ends with the key.
- `compare`: what the replay compares: `ids`, `order`, `total`, `facets`, `totals` (the counts
  view), or `counts` (a dashboard). A `studies` request against an ES body of dataset hits takes
  its study id from the `study_details` aggregation, not the hits.
- `changes` (optional): a difference from today, with the design document section that records it
  (`source`), the difference to expect, `status`: `decided`, or `proposed` while that document
  is a proposal, and `rule`: the kebab-case name of the `ParityRule` that the replay reports for it
  (for example `es-hit-cap`). A pair without `changes` expects the same result.
- The replay breaks ties on the ES side as the typed search does (contract section 5), so that the
  pages of the two sides can agree: `datasetId` for dataset hits, `studyId` for study buckets, and
  `studyId` then the asset key for asset rows, in the browser step where the browser sorts. Where
  the ES body has no sort and the typed request sorts, the replay first adds the typed sort to the
  ES body, so that a result over one page gives the same ids.
