# Retire Workspace Access Field Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Remove the free-text workspace `access` field from duos-ui and from the typed search contract, and keep stored values.

**Architecture:** duos-ui drops the form input, the Data Library column, the `workspaceAccess` filter and the search field. An edit still spreads the stored workspace, so a stored `access` goes back unchanged. consent drops `access` and `workspaceAccess` from the typed search registry fixture and its plan doc.

**Tech Stack:** duos-ui: React, TypeScript, Vitest, Testing Library. consent: JSON fixtures, Markdown.

**Spec:** `docs/superpowers/specs/2026-12-02-retire-workspace-access-field-design.md` (consent repo)

## Global Constraints

- Keep stored `access` values. Never delete `access` from a workspace object on save.
- `accessManagement` stays optional.
- duos-ui work goes on a new branch `gr-dt-4305-retire-workspace-access`, cut from `origin/gr-dt-4303-asset-data-use-columns` (PR #4200), in a separate git worktree. Do not touch the user's main duos-ui checkout.
- consent work goes on a new branch `gr-dt-4305-retire-workspace-access`, cut from `origin/develop`, not from the DT-4325 commits in this worktree.
- duos-ui checks: `npx vitest run <spec files>`, then `npm test`, `npm run lint` and `npx tsc --noEmit`.
- PRs are drafts. Titles: `[DT-4305][risk=low] ...`.

## Review Focus

1. Edit of a workspace that has a stored `access`: the saved object still has the same `access`. (Task 1 test)
2. An old bookmarked URL with `?workspaceAccess=open`: the Data Library loads, and no filter is applied. (Task 2 test)
3. A global search for a word that appears only in a workspace's `access`: the search query does not include `study.assets.workspaces.access`. (Task 2 test)
4. A new workspace saved from the form: the saved object has no `access` key. (Task 1 test)
5. The Workspaces filter panel: it shows the Tools, Platform and Cloud sections only. (Task 2 test)

---

### Task 1: Remove the Access input from the workspace form (duos-ui)

**Files:**
- Modify: `src/components/workspaces_list/WorkspaceAddEdit.tsx` (remove `access: ''` from `defaultWorkspace`, and the input with `id="access"`)
- Modify: `src/types/model.ts` (the workspace type's `access?: string`: add `/** @deprecated Read-only. Use accessManagement. */`)
- Test: `test/components/workspaces_list/WorkspaceAddEdit.spec.tsx`

- [ ] **Step 1: Create the worktree and branch.** `git -C /Users/grushton/develop/duos-ui worktree add -b gr-dt-4305-retire-workspace-access <path> origin/gr-dt-4303-asset-data-use-columns`, then `npm ci` there.
- [ ] **Step 2: Change the specs to fail.**
  - Remove the `user.type(... '#access' ...)` lines from the existing tests.
  - `it('shows no free-text Access input')`: `expect(container.querySelector('#access')).toBeNull()`.
  - `it('keeps a stored access value when a workspace is edited')`: open with a workspace that has `access: 'controlled'`, change the name, save, and `expect(saved.access).toBe('controlled')`.
  - `it('saves a new workspace without an access key')`: `expect(saved).not.toHaveProperty('access')`.
- [ ] **Step 3: Run the spec.** Expected: the first and third new tests FAIL.
- [ ] **Step 4: Make the change in the form and the type.**
- [ ] **Step 5: Run the spec.** Expected: PASS.
- [ ] **Step 6: Commit.** `[DT-4305] Remove the free-text Access input from the workspace form`

### Task 2: Remove the Access column, filter and search field (duos-ui)

**Files:**
- Modify: `src/components/data_library/columns/workspaceColumns.tsx` (remove `truncatedTextColumn<WorkspaceAsset>('access', 'Access', 120)`)
- Modify: `src/components/data_library/assets/workspaceAsset.ts` (remove `'study.assets.workspaces.access'` from `searchFields`, and the `workspaceAccess` match)
- Modify: `src/components/data_library/filterRegistry.ts` (the key in the union and list, the `checkbox` kind, the `[]` default, both switch cases, the `workspaceAccess` clause)
- Modify: `src/hooks/useLibraryPageState.ts`, `src/hooks/useLibraryUrlState.ts`, `src/libs/dataLibraryFilterConfig.ts`, `src/types/library.ts` (both `workspaceAccess` members)
- Test: the specs for each file above: `workspaceColumns.spec.tsx`, `workspaceAsset.spec.ts`, `filterRegistry.spec.ts`, `LibraryFilters.spec.tsx`, `useLibraryUrlState.spec.tsx`, `useLibraryPageState.spec.tsx`

- [ ] **Step 1: Change the specs to fail.**
  - `workspaceColumns.spec.tsx`: the expected fields are `['name', 'studyName', 'duosIdentifier', 'accessManagement', 'dataUse', 'platform', 'url', 'description', 'tools', 'cloud', 'tags']`.
  - `filterRegistry.spec.ts`: the workspace sections are `['workspaceTools', 'workspacePlatform', 'workspaceCloud']`. Remove the `['workspaceAccess', 'study.assets.workspaces.access']` row.
  - `workspaceAsset.spec.ts`: `expect(workspaceAsset.searchFields).not.toContain('study.assets.workspaces.access')`. Remove the `workspaceAccess` filter cases.
  - `useLibraryUrlState.spec.tsx`: `it('ignores a workspaceAccess URL parameter')`: load with `?workspaceAccess=open`, and expect no `workspaceAccess` key in the filters and no error. Remove the `['workspaceAccess', 'open']` row.
  - Remove `workspaceAccess` from the `EMPTY_FILTERS` objects in `LibraryFilters.spec.tsx` and `filterRegistry.spec.ts`.
- [ ] **Step 2: Run the specs.** Expected: FAIL on the changed expectations.
- [ ] **Step 3: Remove `workspaceAccess` and the `access` column and search field from the source files.** Let `tsc` find any use that is left.
- [ ] **Step 4: Run the specs, then `npm test`, `npm run lint` and `npx tsc --noEmit`.** Expected: all PASS. `git grep -n workspaceAccess src test` finds nothing.
- [ ] **Step 5: Commit.** `[DT-4305] Remove the free-text Access column, filter and search field`

### Task 3: Remove access from the typed search contract (consent)

**Files:**
- Modify: `src/test/resources/fixtures/typed-search/registry/assets.json` (the workspaces entry: `access` in `fields` and `sorts`, `workspaceAccess` in `filters` and `facets`)
- Modify: `docs/plans/typed-search-assets-registry.md` (lines 125 and 195, and any other workspace `access` mention)

- [ ] **Step 1: Branch.** `git switch -c gr-dt-4305-retire-workspace-access origin/develop`.
- [ ] **Step 2: Edit the fixture and the doc.** Keep `access` in the publications and presentations entries: that is a different field.
- [ ] **Step 3: Check.** `python3 -m json.tool` on the fixture passes. `git grep -n -i 'workspaceAccess\|workspaces.access' src docs` finds nothing. `git grep -l 'typed-search/registry' src/test` shows which tests read the fixture; run them with the javac and JUnit launcher recipe. If no test reads it, record that.
- [ ] **Step 4: Commit.** `[DT-4305][risk=no] Remove workspace access from the typed search registry`

### Task 4: Draft PRs

- [ ] **Step 1: duos-ui.** Push and open a draft PR with base `gr-dt-4303-asset-data-use-columns`. Title `[DT-4305][risk=low] Retire the free-text workspace access field`. The description says that it stacks on #4200, that stored values stay, and that DT-4576 adds the backend check.
- [ ] **Step 2: consent.** Push and open a draft PR with base `develop`. Title `[DT-4305][risk=no] Remove workspace access from the typed search registry`.
