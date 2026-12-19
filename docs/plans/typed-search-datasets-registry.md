# Typed Search — Dataset View Registry

Ticket: [DT-3848](https://broadworkbench.atlassian.net/browse/DT-3848) (slice 2a of 6)

**Status: proposal (2026-11-25).** This document defines the `datasets` view of
[`typed-search-contract.md`](typed-search-contract.md) ("the contract"): its keys, its search
fields, the rules that the server adds for each scope, and its projections.
[`typed-search-examples-datasets.md`](typed-search-examples-datasets.md) has a request and a
response for each caller. "Design" refers to
[`elasticsearch-to-postgresql-plan.md`](elasticsearch-to-postgresql-plan.md).

The duos-ui sources are at duos-ui `origin/develop` (`7714385a`). The ES field names come from the
consent document builder (`ElasticSearchService`, `DatasetTerm`, `StudyTerm`, `DacTerm`,
`UserTerm`, `DataUseTerm`).

## 1. Keys

"Filter" gives the match of a filter on the key (contract section 4).

| Key | Holds | Filter | Facet | Sort | Today (ES) |
| --- | --- | --- | --- | --- | --- |
| `datasetName` | text | — | — | Yes | Sort on `datasetName.keyword` |
| `datasetIdentifier` | text | — | — | Yes | Sort on `datasetIdentifier.keyword` |
| `studyName` | text | — | — | Yes | Sort on `study.studyName.keyword` |
| `accessManagement` | text | One of | Yes | Yes | `term` on `accessManagement.keyword` |
| `dataUse` | list of codes | One of, without regard to case | Yes | — | `match` on `dataUse.primary.code` |
| `dataUseModifiers` | list of codes | One of, without regard to case | Yes | — | `match_phrase` on `dataUse.secondary.code` |
| `dataType` | list of text | One of, without regard to case | Yes | — | `match` on `study.dataTypes` |
| `dac` | text (DAC name) | One of, without regard to case | Yes | Yes | `match_phrase` on `dac.dacName` |
| `participantCount` | number | Range | — | Yes | `range` on `participantCount` |
| `soApprovalModel` | text | One of | — | — | `term` on `soApprovalModel.keyword` |
| `instantApproval` | boolean | One of (`true` or `false`) | — | — | `term` on `instantApprovalEligible` |

- A filter on a key that holds a list matches a dataset if one element is one of the values
  (design section 4.2). `dataUseModifiers` matches a full code: `RS-G` does not match `RS-PD`.
- `instantApproval`: a dataset with no value matches neither `true` nor `false`, as today.
- `dataUseModifiers` facets need `size` 50: the vocabulary has more than 10 codes
  (`datasetAsset.ts` `FILTER_AGGS`).
- The Submissions table also marks its Dataset Submitter column as sortable
  (`submissionColumns.tsx`), but ES cannot sort it today, and the view has no sort key for it.
  duos-ui turns sorting off on that column (DT-4512).
- The asset filter keys of the library (for example `publicationJournal`) are also keys of the
  `datasets` view. They narrow the studies of the datasets, as today. Slice 3 lists them.

## 2. Search fields

The `search` text matches the search fields of the library: the union of the search fields of
every asset type (`ALL_SEARCH_FIELDS`, `assets/index.ts`), as the Datasets tab and the Submissions
page do today. The dataset fields of that union are `datasetName`, `datasetIdentifier`,
`dataLocation`, `dataUse.primary.code`, `dataUse.secondary.code`, `study.description`,
`study.studyName`, `study.species`, `study.piName`, `study.dataCustodianEmail`, and
`study.dataTypes`. Slice 3 lists the fields that the study and asset types add (for example the DAC
name, the phenotype, the study tags, and the publication titles).

A match on a study or asset field returns each dataset of that study. The registry can remove a
field from the search of a scope or a role (contract section 4). A row whose fields a grant limits
is searched only on the fields it returns (section 3, "Rows with limited fields").

## 3. Server rules for each scope

The server adds these rules to each `datasets` query. The caller cannot remove them.

| Scope | Public visibility rule | Approved rule | Has a study | Callers |
| --- | --- | --- | --- | --- |
| `library` | Yes | Yes | Yes | Data Library, Datasets tab |
| `ownedByMe` | No: every role that can use the scope is exempt | No | Yes | Submissions, Datasets tab |
| `dacIds` | No | No | No | DAC Datasets, Manage DAC, DAC profile |
| `studyId` | Yes, with the DAC Member grant; a hidden study gets 404, but a user whose only grant is the dataset creator gets the datasets they created | No | Yes (by the scope) | Study page |
| `datasetIds`, `datasetIdentifiers` | Yes, with the DAC Member grant, and the submitted DAR grant with the `dataUse` projection only; a hidden dataset gets 404 | No | No | DAR review, DUC addendum, dataset page |

- **Public visibility rule:** the study has `publicVisibility = true`, or the user has one of the
  grants of contract section 3 (Q6): the Chairperson, Data Submitter, Admin, or Signing Official
  role; membership of the DAC of the dataset, in the study scope and the two dataset scopes; the
  creator or a custodian of the study; the creator of the dataset; a submitted DAR of the user
  that has the dataset, in the two dataset scopes with the `dataUse` projection only. A user whose
  only grant on a hidden dataset is a submitted DAR gets 404 for `detail`: the DAR pages read
  `dataUse`, and the PI name and custodian emails of `detail` stay with the other grants. A dataset
  without a study has no study visibility and stays visible, as today. The study page and the two
  dataset scopes have no visibility rule today, so this is a change for a Researcher (Q6). The
  design gives the Submissions page "same as the Data Library"; the page does not send the rule
  today, and each role that can use `ownedByMe` is exempt, so the result is the same.
- **Approved rule:** a controlled dataset appears only with `dacApproval = true`
  (`APPROVED_CONTROLLED_SHOULD` in `datasetAsset.ts`).
- **Has a study:** every Data Library, Submissions, and study page query sends `exists: study`
  today (`useLibraryData.ts`, `useStudyDetailsData.ts`, design section 4.2). The v1 callers do not.
- **Rows with limited fields:** a row whose fields a grant limits is not searched, filtered, faceted
  or sorted on a field that the limit takes from it, so `total`, the facet counts and the order
  reveal no such field. For the fields that the limit takes, the row counts as a row without a
  value: a filter on them does not match it, it is in no bucket of their facets, and a sort on them
  puts it last (contract section 5, "Nulls"). Rows that no grant limits keep the search fields of section 2
  and the keys of section 1.
  - A row that the user sees only through the submitted DAR grant returns the `dataUse` fields. Its
    search matches only those fields, and of the keys of section 1 only the `dataUse`,
    `dataUseModifiers` and `dac` filters and facets and the `dac` sort read it. So
    `{ "datasetIds": [X] }` with a `dataType` facet, a `participantCount` range or a `datasetName`
    sort shows nothing of a hidden dataset X.
  - A row of a DAC where the user is only a Member leaves out the personal fields of `dacTable`
    (section 5). Of these, the search reads `study.piName` and `study.dataCustodianEmail`
    (section 2), so a search for a PI name or a custodian email does not match the row. No filter,
    facet or sort key reads them. The search also does not match the row on the search fields of
    the asset types (`DatasetRowClass.searchFields`). An asset filter still reads the row. The
    limit takes only the six personal fields: each key of section 1 and each other search field
    of section 2 still reads the row, also for a field that `dacTable` does not return. The limit
    applies only with `dacTable`. With another projection, such as `dataUse`, the search matches
    the row as a full row, on the personal fields too, as the `library` search does (section 5).
  - A row of a study that is not public and that the user sees only through the dataset creator
    grant returns each field of the projection. The assets of the study stay hidden from that user
    (contract section 3), so no asset filter reads the row and the search does not match it on the
    search fields of the asset types. The same applies to a row that only the dataset creator grant
    and the submitted DAR grant show together: neither grant shows the assets.

## 4. Projections

`dataUse` is `{ "primary": [ { "code", "description" } ], "secondary": [ { "code", "description" } ] }`,
as in the ES document. duos-ui shows the description ("DS (disease)", tooltips), and DAR review
groups datasets by the full object. `dataUse` is always present in a projection that has it, with
empty lists when the dataset has no codes; any other field without a value is absent (contract
section 7).

The default projection of the `datasets` view depends on the scope (section 5).

| Projection | Fields | Callers |
| --- | --- | --- |
| `library` | `datasetId`, `datasetIdentifier`, `datasetName`, `study.studyId`, `study.studyName`, `accessManagement`, `dacApproval`, `requestLocation`, `soApprovalModel`, `participantCount`, `dacId`, `dac.dacName`, `dataLocation`, `url`, `instantApprovalEligible`, `dataUse` | Data Library Datasets tab, study page grid (`datasetColumns.tsx`, `DataLibrary.tsx`, `StudyDetails.tsx`) |
| `submission` | The `library` fields, and `createUserDisplayName`, `study.dataCustodianEmail`, `deletable` | Submissions, Datasets tab (`submissionColumns.tsx`) |
| `dacTable` | `datasetId`, `datasetIdentifier`, `datasetName`, `dacId`, `dac.dacName`, `dac.dacEmail`, `dacApproval`, `deletable`, `hasInstitutionCertification`, `dataUse`, `dataLocation`, `url`, `createUserDisplayName`, `submitter.displayName`, `study.studyId`, `study.studyName`, `study.phsId`, `study.description`, `study.species`, `study.piName`, `study.dataTypes`, `study.dataCustodianEmail`, `study.dataSubmitterEmail` | DAC Datasets: the grid (`datasetGridColumns.tsx`, `DACDatasetApprovalStatus.tsx`) and its search in the browser (`filterDatasetTerms` in `libs/utils.ts`) |
| `dataUse` | `datasetId`, `dacId`, `dac.dacId`, `dac.dacName`, `dataUse` | Manage DAC and DAC profile (`dacDatasetGrid.tsx`), DAR review and DUC addendum (`BucketUtils.ts`, `DatasetList.tsx`, `DucAddendum.tsx`) |
| `selection` | `datasetId`, `accessManagement`, `dacApproval`, `dacId` | Study page "select all" (`isRowSelectable` in `datasetAsset.ts`, and the DAC ids) |
| `detail` | `datasetId`, `datasetIdentifier`, `datasetName`, `accessManagement`, `requestLocation`, `dataLocation`, `url`, `participantCount`, `dacId`, `instantApprovalEligible`, `dataUse`, `study.studyName`, `study.description`, `study.phenotype`, `study.piName`, `study.dataCustodianEmail` | Dataset page (`DatasetStatistics.tsx`) |

## 5. Projections for each scope

A projection that this table does not permit for the scope, or for the role of the user, gets a 400.
This keeps names and email addresses in the responses of the pages that show them today:

- `dacTable` is for the DAC Datasets page, which only a Chairperson can open today
  (`AppRoutes.tsx`). Roles are per DAC, and the page sends the DAC of each role of the user
  (`DACDatasets.tsx`), Member DACs included. So the projection applies to each row: a row of a DAC
  that the user chairs has all the `dacTable` fields, and a row of a DAC where the user is only a
  Member has them without the personal fields of `dacTable` in the table below:
  `createUserDisplayName`, `submitter.displayName`, `dac.dacEmail`, `study.piName`,
  `study.dataCustodianEmail` and `study.dataSubmitterEmail`. The Member grant already lets the user
  read the other fields, and the page search, which runs in the browser, keeps finding the row by
  its name, identifier and study name, but not by PI or custodian. An Admin gets all the `dacTable` fields in each row. A user who
  chairs none of the requested DACs gets a 400 for `dacTable`; a Member uses the DAC scope with
  `dataUse`.
- `detail` is for the dataset page, which looks up one dataset; a list of two or more ids gets a
  400, so a caller cannot read these fields for many datasets in one request. A caller can still
  send one `detail` request for each id in turn and read the same fields for each dataset that is
  visible to them, as the dataset page and the ES endpoints allow today; the one-id rule keeps a
  page from doing this in bulk, it is not a limit on what a user can read. A rate limit for the
  endpoint is a server decision (DT-3849).

The table controls the fields that a response returns, not the fields that the `search` text
matches, except for a row whose fields a grant limits, which is searched only on the fields it
returns (section 3). The `library` search matches `study.piName` and `study.dataCustodianEmail` (section 2), so
a caller can test whether a name or an email belongs to a dataset from the results, as today. The
Studies tab shows both fields today. DT-3844 lists the search fields (`DatasetSearchField`,
`AssetSearchField`) and the fields that each row matches (`DatasetRowClass.searchFields`). It keeps
the match on the personal fields until DT-4503 decides (point O4).

| Scope | Permitted projections | Default |
| --- | --- | --- |
| `library` | `library` | `library` |
| `ownedByMe` | `library`, `submission` | `submission` |
| `dacIds` | `dacTable` (a Chairperson of at least one of the DACs, or an Admin; each row as above), `dataUse` | `dacTable` for a Chairperson of one of the DACs or an Admin, `dataUse` otherwise |
| `studyId` | `library`, `selection` | `library` |
| `datasetIds`, `datasetIdentifiers` | `dataUse`, and `detail` with a list of one id or identifier | `dataUse` |

**Personal data in each projection** (design section 3.1a):

| Projection | Personal data fields |
| --- | --- |
| `library`, `selection`, `dataUse` | None |
| `submission` | `createUserDisplayName`, `study.dataCustodianEmail` |
| `dacTable` | `createUserDisplayName`, `submitter.displayName`, `dac.dacEmail`, `study.piName`, `study.dataCustodianEmail`, `study.dataSubmitterEmail` |
| `detail` | `study.piName`, `study.dataCustodianEmail` |

Today each signed-in user can read every one of these fields through the ES endpoints. The table
above is the proposal for DT-3844, which enforces the field rules.
