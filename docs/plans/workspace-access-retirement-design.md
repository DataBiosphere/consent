# Retire the free-text workspace access field (DT-4305)

## Intent

After the DT-4325 migration, submitters must not be able to enter new free-text `access` values,
and Data Library users must see only the structured `accessManagement`. This closes the gap in
which a workspace saved after the migration has only `access`.

## Goals

- duos-ui shows no free-text workspace `access`: no column, no filter, no form input.
- The global Data Library search does not search `study.assets.workspaces.access`.
- The typed search registry fixture in consent does not list `access` or `workspaceAccess` for
  workspaces.

## Non-goals

- Make `accessManagement` required. The user decided on 2026-12-02 to keep it optional for now.
- Reject or strip `access` in the consent backend. That is approach B, a separate ticket after
  this one.
- Drop the `study_workspace.access` column or remove `access` from `Workspace.yaml`. It is already
  marked `deprecated`.

## Anti-goals

- Lose stored `access` text. The values that the migration could not map stay stored until a team
  decision drops them.

## Approaches

| Approach | Trade-off | Decision |
|---|---|---|
| A. Remove the field from the UI only, keep stored values | Small, no data loss. A direct API client can still send `access`. | Chosen |
| B. A, and consent rejects a changed `access` | Closes the API path; needs a stored-value rule. | Separate ticket, after A |
| C. A, and consent strips `access` and drops the column | Loses unmapped text without a team decision. | Rejected |

The user approved approach A on 2026-12-02.

## Design

### duos-ui (PR #4204; first stacked on PR #4200, and based on `develop` after DT-4303 merged)

1. `workspaceColumns.tsx`: remove the `access` column. Update its spec.
2. Remove the `workspaceAccess` filter everywhere: `filterRegistry.ts` (key, kind, default, the
   two switch cases, the query builder), `useLibraryPageState.ts` (filter list and options),
   `useLibraryUrlState.ts` (key and URL param), `dataLibraryFilterConfig.ts`, `types/library.ts`
   (both types) and `workspaceAsset.ts` (the client-side match). Update the specs.
3. `workspaceAsset.ts`: remove `study.assets.workspaces.access` from `searchFields`.
4. `WorkspaceAddEdit.tsx`: remove the "Access" input and `access` from `defaultWorkspace`. Save
   still spreads `...current`, so an edit sends back the stored `access` unchanged.
5. `types/model.ts`: keep `access?: string` on the workspace type, marked `@deprecated`, because
   the stored value still passes through an edit.
6. An old URL with `workspaceAccess=...` must load without error; the parameter is ignored.

### consent

1. `src/test/resources/fixtures/typed-search/registry/assets.json`: remove `access` from the
   workspace `fields` and `sorts`, and remove the `workspaceAccess` filter. Update any fixture or
   test that depends on them.

## Release

The UI change does not depend on the migration. Release it in the same window as DT-4325, so
the 2 known workspaces show an empty Access Management cell only until the resync.

## Left to the builder

- Test names, and whether removed specs are deleted or changed.
- The two consent typed-search asset fixtures for publications and presentations use an
  unrelated `access` key; leave them.
