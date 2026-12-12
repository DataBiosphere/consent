# GA4GH Passport Compliance Road Map

Epic: [DT-3021](https://broadworkbench.atlassian.net/browse/DT-3021)

This document compares the Passport code in Consent with the GA4GH specifications. It lists the gaps
and gives a sequence of small tasks that close them.

## Specifications

The analysis uses these two documents, read on 2026-12-07 from the
[ga4gh/aai](https://github.com/ga4gh/aai) repository.

| Short name | Document | Version |
| --- | --- | --- |
| Passport | [`AAI/ga4gh_passport_v1.md`](https://github.com/ga4gh/aai/blob/master/AAI/ga4gh_passport_v1.md) | 1.2.1 |
| AAI | [`AAI/AAIConnectProfile.md`](https://github.com/ga4gh/aai/blob/master/AAI/AAIConnectProfile.md) (Authentication and Authorization Infrastructure OpenID Connect Profile) | 1.2.1 in `AAI/VERSIONS.md`. The revision table in the file stops at 1.2.0. |

The links in the Consent code and API documents point to older locations. Two of those locations
(`ga4gh.github.io/data-security/...`) now return HTTP 404.

## Terms

The AAI document defines these roles. A service can have more than one role.

| Role | Meaning |
| --- | --- |
| Visa Assertion Source | The organization that makes a statement about a user. Example: a Data Access Committee (DAC). |
| Visa Issuer | A service that signs Visas. It does not have to be an OpenID Provider. |
| Broker | An OpenID Provider that authenticates the user, collects Visas, and gives them to a Clearinghouse. |
| Passport Issuer | A Broker that puts Visas into one signed Passport token. |
| Passport Clearinghouse | A service that reads Visas and makes an access decision. |

A Visa is a signed JSON Web Token (JWT). The Passport Claim (`ga4gh_passport_v1`) is a list of Visas.
A Passport is a signed JWT that contains the Passport Claim.

## Current Code

| Part | Location | Behavior |
| --- | --- | --- |
| Endpoint | `resources/PassportResource.java` | `GET /api/passport/userinfo`. The Admin role is necessary. It returns JSON. |
| Service | `service/passport/PassportService.java` | It builds one `AffiliationAndRole` visa, one `ResearcherStatus` visa, and one `ControlledAccessGrants` visa for each approved dataset. |
| Claim types | `service/passport/AffiliationAndRole.java`, `ResearcherStatus.java`, `ControlledAccessGrants.java` | Each class supplies `type`, `asserted`, `value`, `source`, and `by`. |
| Records | `PassportClaim.java`, `Visa.java`, `VisaClaim.java` | Plain Java records. Jackson writes them as JSON objects. |
| Grant data | `DatasetDAO.getApprovedDatasets`, `ApprovedDatasetMapper` | Datasets with a final approval vote on a request that the user submitted in the last 365 days. The query also requires a Library Card. |
| Authentication | `authentication/DuosUserAuthenticator.java`, `OAuthAuthenticator.java`, `AuthorizationHelper.java` | The proxy validates the bearer token. Consent reads four claims: `aud`, `access_token`, `email`, `name`. |
| Token relay | `resources/OAuth2Resource.java`, `service/OidcService.java` | `/oauth2/authorize` redirects to the external authority. `/oauth2/token` posts to it and can add a client secret. |
| API document | `assets/paths/passportUserInfo.yaml`, `assets/schemas/PassportClaim.yaml`, `Visa.yaml`, `VisaClaim.yaml` | The schema shows each visa as a JSON object. |
| Tests | `PassportServiceTest`, `PassportResourceTest` | The service test checks the count and the fields of the visa objects. The resource test calls the method on a mock and checks the HTTP status. No test checks the role restriction or the token. |

Important facts:

- Consent has no signing key and no direct dependency on a JWT library in `pom.xml`.
- The constant `PassportService.ISS` (`https://duos.org`) has four uses: the visa `iss`, the `source` of
  two visa types, the `value` of `ResearcherStatus`, and the prefix of the dataset URL in a grant.
- Consent is not an OpenID Provider. An external authority issues the access tokens. Consent only
  relays the authorization request and the token request.
- The epic is in the Blocked status. It has no comment that gives the cause.

## Gap Analysis

Status values: **Pass**, **Partial**, **Fail**, **Decision** (a product or design decision is necessary), **Not applicable** (a Broker duty).

### Visa format

| ID | Requirement | Level | Current behavior | Status |
| --- | --- | --- | --- | --- |
| F1 | A Visa is a JWS Compact Serialization string. Passport, "Visa Requirements". | MUST | Each visa is a JSON object. | Fail |
| F2 | A Visa Issuer signs each Visa. AAI, "Conformance for Visa Issuers" 1.1.2. | MUST | No signature. No key. | Fail |
| F3 | The signature algorithm is `ES256` or `RS256`. AAI, "Signing Algorithms". | MUST | Not applicable until F2. | Fail |
| F4 | The header contains `jku`, and the issuer supplies that endpoint for the public key. AAI, Visa Issuers 1.1.3. | MUST | No header. No key endpoint. | Fail |
| F5 | The header `typ` is `vnd.ga4gh.visa+jwt`. `JWT` is also permitted. Passport, "typ". | OPTIONAL, value RECOMMENDED | No header. | Partial |
| F6 | The header has `kid` and the payload has `jti`. Passport, "Visa Format". | Shown in the format | Absent. | Fail |
| F7 | The payload has `iss`, `sub`, `iat`, `exp`. Passport, "Visa Format". | MUST | The four fields are present, but `sub` can be null. See the notes. | Partial |
| F8 | If `scope` is present, it does not contain `openid`. AAI, Visa Issuers 1.1.6. | MUST | `scope` is absent. | Pass |

Notes on F7:

- `sub` has two sources. The usual path copies `googleSubjectId` from the Sam user record
  (`SamDAO.getCombinedUserStatusInfo`). The registration path copies `userSubjectId`
  (`AuthorizationHelper.getUserStatusInfo`). The Sam record also has a different `id` field.
- `PassportService` uses its fallback only if the status object is null. If the object is present
  and the identifier is null, the visa gets a null `sub`.
- The fallback is `internal_subject_id_<userId>`. This is a second identifier for the same person.
- `iss` is DUOS, but `sub` comes from Sam. A Clearinghouse cannot match this pair to the Broker
  identity without a `LinkedIdentities` visa (see C8).
- `iss` is a constant. Dev and staging issue visas with the production issuer.

| ID | Requirement | Level | Current behavior | Status |
| --- | --- | --- | --- | --- |
| F9 | `iss` and `sub` identify one person in one environment. Passport, "Visa Identity". | Intent | `iss` is a constant. `sub` has two sources, a fallback value, and no null check. | Fail |

### Visa content

| ID | Requirement | Level | Current behavior | Status |
| --- | --- | --- | --- | --- |
| C1 | `type`, `asserted`, `value`, `source` are present. Passport, "Visa Object Claims". | MUST | All are present. | Pass |
| C2 | `source` is a URL of 255 characters or less, and it names the organization that made the assertion. Passport, "source" and "URL Claims". | MUST | `ControlledAccessGrants.source()` returns the DAC name, which is free text. The query reads the DAC from the current `dataset.dac_id`. `updateDatasetDacId` can change that value, so the name can be a DAC that did not make the decision. | Fail |
| C3 | `ControlledAccessGrants`: `value` is a URL and `by` is present. | MUST | `value` is `https://duos.org/dataset/<identifier>`. `by` is `dac`. | Pass |
| C4 | `asserted` is the time when the source made the assertion. Passport, "asserted". | REQUIRED, accuracy RECOMMENDED | For a grant, the result is near the date when the user submitted the request, not the date of the DAC decision. The mapper adds 365 days and the claim subtracts one calendar year. | Partial |
| C5 | A Visa Issuer asserts that each Visa comes from its Visa Assertion Source. AAI, Visa Issuers 2. | Assertion | `ResearcherStatus` goes to each user with `by = so`. A user with no Library Card gets it too. | Fail |
| C6 | `ResearcherStatus.value` is a URL that shows the standard the researcher met. It SHOULD resolve to a page that describes the process. | MUST (URL), SHOULD (page) | `value` is `https://duos.org`. It names no standard and no process. | Partial |
| C7 | `AffiliationAndRole.value` is `<role>@<organization>`. The role is `faculty`, `student`, `member`, or a custom role agreed with GA4GH. With no affiliated institution, the organization MUST be `no.organization`. | MUST | The role is always `faculty`. The organization is the email domain. The code does not read the institution of the user. It uses `no.organization` only if the email has no domain. `source` is DUOS, and `by` is `so` if a Library Card exists. | Fail |
| C8 | `AcceptedTermsAndPolicies` and `LinkedIdentities` visas. | Optional types. Necessary for some consumers. | Not issued. Tickets DT-3045 and DT-3046 exist. | Decision |
| C9 | `conditions` claim. | OPTIONAL | Not used. | Pass |
| C10 | For `by = so`, the signing official has authority in the `source` organization. Passport, "by". | Definition | `ResearcherStatus` and `AffiliationAndRole` use `by = so` with `source = https://duos.org`. The signing official is in the institution of the researcher, not in DUOS. | Decision |
| C11 | The spec links in the code and the API documents are correct. | Maintenance | The links point to old locations. | Fail |
| C12 | Each grant visa comes from one approval record. AAI, Visa Issuers 2. | Assertion | The query selects the last vote by `create_date`, but a vote that changes writes `update_date`. The query has no `ORDER BY`. `ApprovedDatasetReducer` replaces rows with the same request code and dataset. `PassportService` keeps the first row for each dataset. A renewal can lose to an older request. | Fail |

Notes:

- C5 is the most important content defect. The visa states that a signing official vouched for the
  user when no such record exists. Only an Admin can call the endpoint. This analysis did not check
  who calls it.
- `researcher-status-decoupling-plan.md` does not fully close C5. It withholds the visa from inactive
  researchers. But it records Admin-created Library Cards as `SIGNING_OFFICIAL`, which becomes
  `by = so`. It also gives `by = system` to an active user with no activation record. C5 stays open
  until DUOS can show who vouched, or withholds the visa.
- C5 and C10 belong together. The `source` and `by` pair must name the organization and the authority
  that made the assertion.
- C7 needs a rule and a code change. An `Institution` record has a list of domains, but this
  analysis did not check how DUOS verifies it.
- C10 is a decision. `researcher-status-decoupling-plan.md` says that `source()` does not change.
  The options are: use the institution as `source`, or keep DUOS as `source` and change `by`.
- C8 depends on the consumer. For the published version of Registered Access, the two visas
  `ResearcherStatus` and `AcceptedTermsAndPolicies` must have the value
  `https://doi.org/10.1038/s41431-018-0219-y` (Passport, "Registered Access"). A different URL
  describes a different policy. `AcceptedTermsAndPolicies` also needs a record that the user accepted
  the terms, and a `by` claim.

### Delivery

| ID | Requirement | Level | Current behavior | Status |
| --- | --- | --- | --- | --- |
| D1 | A response contains the Passport claim only if the caller gives a Passport-Scoped Access Token. Passport, "General Requirements" 4. | MUST | Consent does not read the token scope. `ClaimsCache` keeps each `OAUTH2_CLAIM` header, but this analysis did not check whether the proxy sends a scope header. | Fail |
| D2 | A Broker is an OpenID Provider with discovery, a `jwks_uri`, a Token Endpoint, and a UserInfo Endpoint. AAI, "Conformance for Brokers" 1 and 2. | MUST for a Broker | Consent is not an OpenID Provider. The path contains `userinfo`, but it is not the UserInfo Endpoint of the token issuer. | Not applicable |
| D3 | The user approves the release of claims. AAI, Brokers 6. | MUST for a Broker | No such step. | Not applicable |
| D4 | Token Exchange returns a Passport JWT with `typ` `vnd.ga4gh.passport+jwt`. AAI, "Passport Format". | MAY implement. The format is a MUST if implemented. | Not implemented. | Not applicable |
| D5 | A researcher can read their own visas. | Product need | Only an Admin can call the endpoint. | Fail |
| D7 | A Broker can get the Visas of a user from DUOS on a secure channel. AAI, "Flow of Assertions". | Product need, with a MUST for security | No interface for a Broker. | Fail |
| D8 | A Clearinghouse trusts the Visa Issuer, the Visa Assertion Source, and the Broker. Passport, "General Requirements" 8.3. | MUST for a Clearinghouse | No agreement with a Broker or a Clearinghouse. | Fail |
| D6 | A Visa does not outlive the grant it describes. Passport, "exp". | Intent of `exp` | Each visa lives one hour. A grant that ends in that hour stays in the visa. Ticket DT-3050 exists. | Partial |

D2, D3, and D4 apply to a Broker. DUOS is a Visa Issuer only (see [Target Role](#target-role)), so they
are not gaps. A different service has the Broker role and must obey them.

### Not assessed

- The Clearinghouse rules. DUOS does not consume Passports.
- The pattern rules for `conditions` and the rules for custom Visa Types. DUOS uses neither.
- Whether the dataset URL in C3 resolves to a page that a policy maker can read.

## Target Role

The AAI document lets a Visa Issuer exist without the Broker role. The two targets are:

| Target | Scope | Work in Consent | Work outside Consent |
| --- | --- | --- | --- |
| A. Visa Issuer only | Sign correct Visas. Publish the public key. Give the Visas to a Broker. | Phases 1, 2, 3 | Agreement with the operator of a Broker |
| B. Broker and Passport Issuer (not selected) | Target A, plus the OpenID Provider duties, the scope, user consent, and (optional) Token Exchange. | Phases 1 and 2, plus a new plan | Changes to the identity provider that issues DUOS tokens |

**Decision (2026-12-07): Target A. DUOS is a Visa Issuer only.** Target B stays in this document as a
record of the option that the team did not select.

## Risks of the Visa Issuer Role

| Risk | Effect | Control |
| --- | --- | --- |
| No Broker agrees to carry DUOS visas. | Signed visas have no consumer. | Decision 0.2 before Phase 2. |
| A Clearinghouse does not trust DUOS, a DAC, or the Broker. | The Clearinghouse must ignore the visas (Passport, "General Requirements" 8.3). | Step 3.1 and step 3.5. |
| The Broker identity of a user is unknown to DUOS. | DUOS cannot issue a true `LinkedIdentities` visa. | Step 3.1 defines who proves the link. |
| A Visa Document Token has no revocation. | A grant that DUOS withdrew stays usable until `exp`. | Short `exp` (step 1.6) and a refresh rule (step 3.1). |
| DUOS cannot give a researcher a Passport. | Only a Broker can do that. | Name the Broker in decision 0.2. |

## Road Map

Each row is one ticket and one small pull request. Keep the endpoint Admin-only until Phase 3.

### Phase 0: Decisions

| Step | Decision | Necessary before | Owner |
| --- | --- | --- | --- |
| 0.1 | Target A or Target B. **Decided: Target A.** | Done | Done |
| 0.2 | The first Broker and the first Clearinghouse, and their trust conditions: the subject identifier, the `source` URLs, and whether Registered Access is a goal. | Steps 1.8, 1.9, 1.10, and Phase 2 | Product |
| 0.3 | The cause of the Blocked status on DT-3021. Record it on the epic. | Group B and Phase 2 | Technical lead |
| 0.4 | The `source` and `by` pair for `ResearcherStatus` and `AffiliationAndRole`, and the proof that DUOS has for each. | Steps 1.10 and 1.11 | Product and technical lead |

### Phase 1: Correct content (no signature)

Group A does not depend on a decision. Start it now. It does not wait for decision 0.3. If the cause
of the Blocked status applies to a Group A ticket, stop that ticket and record the cause on it.

| Step | Change | Closes | Ticket |
| --- | --- | --- | --- |
| 1.1 | Update the spec links in the code and the API documents to `ga4gh/aai` 1.2.1. Remove the text that calls the endpoint a Broker UserInfo Endpoint. | C11 | DT-4692 |
| 1.2 | Withhold `ResearcherStatus` from a user with no record of a vouch. | C5 (part) | DT-4693. See the note below. |
| 1.3 | Replace the constant `ISS` with four named values: issuer, `source`, researcher status `value`, and dataset URL prefix. Do not change the strings. | Prepares 1.8 | DT-4694 |
| 1.4 | Select one approval record for each dataset in the Passport path only: add an order, a rule for votes with the same time, and a rule for renewals. Do not remove rows from the shared query. Add tests. See the note on step 1.4. | C12 | DT-4695 |
| 1.5 | Read the decision time of that record. Confirm which column records it (`create_date` or `update_date`). Use it for `asserted`. | C4 | DT-4696 |
| 1.6 | Set the `exp` of a grant visa to the earlier of one hour and the end of the grant. Omit a grant that ended. | D6 | DT-3050 |
| 1.7 | Use one subject identifier for the two Sam paths. Do not issue visas if the identifier is null or blank. Add a test for a null field. | F7, F9 (part) | DT-4697 |

Group B needs decision 0.2 or 0.4.

| Step | Change | Closes | Needs | Ticket |
| --- | --- | --- | --- | --- |
| 1.8 | Read the issuer URL from configuration for each environment. Keep the policy URLs from step 1.3 constant. | F9 | 1.3, 0.2 | New |
| 1.9 | Use a persistent URL for the DAC that made the decision as the `source` of a grant. Decide what to do with a grant if the dataset moved to a different DAC. | C2 | 1.4, 0.2 | New |
| 1.10 | Apply decision 0.4 to `ResearcherStatus`: `source`, `by`, and `value`. If Registered Access is a goal, the `value` is the DOI. If not, publish a page that describes the DUOS process. | C5, C6, C10 | 0.2, 0.4 | New |
| 1.11 | Apply decision 0.4 to `AffiliationAndRole`: issue it only with a verified institution and a true role, use `no.organization` if there is no institution, or stop the visa. | C7, C10 | 0.4 | New |

Note on `researcher-status-decoupling-plan.md`:

- That plan changes `asserted()` and `by()` in the same classes as steps 1.2, 1.10, and 1.11. Agree on
  the merge order before these steps start.
- That plan withholds `ResearcherStatus` from inactive researchers. This closes only a part of
  step 1.2. That plan still issues the visa, with `by = system`, to an active user who has no
  activation record. DUOS has no record of a vouch for that user.
- If that plan ships first, keep step 1.2 open. Close it only after a test confirms that an active
  user with no activation record gets no `ResearcherStatus` visa.
- That plan does not close the remaining part of C5. Step 1.10 does.
- That plan keeps `AffiliationAndRole` for inactive users with `faculty` and the email domain. Step
  1.11 changes that result. Record the conflict in that plan.

Note on step 1.4:

- `DatasetDAO.getApprovedDatasets` has a second caller. `DatasetService.getApprovedDatasets` supplies
  the approved datasets endpoint in `UserResource`. That endpoint returns one row for each request
  code and dataset.
- If the shared query keeps only one approval for a dataset, the endpoint hides a request from the
  researcher. Make the selection in `PassportService`, or in a query that only Passport uses.
- Add a test with two approved requests for one dataset. It must expect two rows from the endpoint
  and one grant visa.

### Phase 2: Signed Visas

| Step | Change | Closes | Ticket |
| --- | --- | --- | --- |
| 2.1 | Make one key pair for each environment. Store the private key as a secret. Write the rotation procedure and the procedure for a compromised key. | F2, F3 | DT-3101 |
| 2.2 | Add a JWT library that supports `ES256` and `RS256`. | F2 | New |
| 2.3 | Add a public HTTPS endpoint that returns the JSON Web Key Set. | F4 | New |
| 2.4 | Sign each visa as a Visa Document Token with `typ`, `alg`, `kid`, `jku`, and `jti`. Return the visas as strings. In the same change, remove the `ga4gh_passport_v1` name from the response and rename the path. Update the API schema. | F1 to F6, D1 | New |
| 2.5 | Add a conformance test. It decodes each visa, verifies the signature with the key set, and checks each MUST in the format table and the content table. | F and C rows | New |

Notes:

- Step 2.4 changes the response format. This analysis did not check who calls the endpoint. Check
  before the change.
- Step 2.4 closes D1 because DUOS then does not return the Passport Claim. Only the Broker returns it.
- Do not start Phase 2 before decision 0.2. A signature makes a wrong `sub` or `source` portable.

### Phase 3: Delivery as a Visa Issuer

| Step | Change | Closes |
| --- | --- | --- |
| 3.1 | Agree with the Broker operator: the transfer method, how DUOS authenticates the Broker, which subjects the Broker can read, who proves the identity link, and how soon the Broker reads again after a withdrawal. | D7, D8 |
| 3.2 | Add the endpoint or the batch transfer from that agreement. Use TLS. Permit only the agreed Broker. Add tests for the access rule. | D7 |
| 3.3 | Issue a `LinkedIdentities` visa, if the agreement gives DUOS a proven Broker identity for the user. | C8, DT-3046 |
| 3.4 | Let a researcher read their own visas. | D5 |
| 3.5 | Publish a page for Broker and Clearinghouse operators: the issuer URL, the key set URL, the Visa types, and the URL formats. | D8 |

### Phase 4: More Visa types

| Step | Change | Ticket |
| --- | --- | --- |
| 4.1 | `AcceptedTermsAndPolicies`. Find or add the record that the user accepted the terms, with its version and date. Include `by`. Move this step before Phase 3 if Registered Access is a goal. | DT-3045 |
| 4.2 | `LinkedIdentities`, if Phase 3 did not add it. | DT-3046 |

### Phase 5: Operation

| Step | Change |
| --- | --- |
| 5.1 | Do one key rotation in each environment with the runbook from step 2.1. |
| 5.2 | Add a monitor for signature errors and for the key set endpoint. |

## Process

1. Agree on the gap table. Correct it before work starts.
2. Make one ticket for each road map row under DT-3021.
3. Start Group A of Phase 1 now. Steps 1.1, 1.2, 1.3, 1.6, and 1.7 are independent. Step 1.5 needs 1.4.
4. Make decisions 0.2 and 0.4 while Group A is in work.
5. Do Group B, then Phase 2. Step 2.4 needs 2.1 to 2.3.
6. Add the conformance test (2.5) as soon as 2.4 merges. Each later pull request adds its checks to it.
7. Test the access rules of each new endpoint in Phase 3 with HTTP tests, not with the conformance test.
8. Update the status column of the gap table in the same pull request that closes a gap.

## Review Record

On 2026-12-07 the Codex command line tool reviewed this plan in read-only mode. Each finding below was
checked against the code or the spec before it changed the plan.

| Finding | Evidence | Change |
| --- | --- | --- |
| The decoupling plan does not fully close C5. | That plan, "Passport" section and the backfill rules. | C5 notes, steps 1.2 and 1.10. |
| A DAC URL can name the wrong DAC. | `DatasetDAO.updateDatasetDacId`; the grant query joins the current `dac_id`. | C2, step 1.9. |
| `sub` can be null and has two sources. | `SamDAO`, `AuthorizationHelper.getUserStatusInfo`, `PassportService`. | F7, F9, step 1.7. |
| The grant query can select the wrong approval. | `VoteServiceDAO`, `ApprovedDatasetReducer`, no `ORDER BY`. | C12, steps 1.4 and 1.5. |
| DUOS cannot deliver a Passport, and the old response keeps the claim name. | Passport, "General Requirements" 4. | D5, step 2.4. |
| The Broker agreement came too late. | Passport, "General Requirements" 8.3. | Decision 0.2, D8, the risks table. |
| `AffiliationAndRole` has a `no.organization` MUST. | Passport, "AffiliationAndRole". | C7, step 1.11. |
| Registered Access needs the DOI value. | Passport, "Registered Access". | C8 note, steps 1.10 and 4.1. |
| Delivery needs security rules. | AAI, "Flow of Assertions". | D7, steps 3.1 and 3.2. |
| The steps in a phase were not independent. | `PassportService.ISS` has four uses. | Step 1.3, Process. |
| `typ` is not a MUST. | Passport, "typ". | F5. |

Codex did not check the production Sam data, the proxy headers, the callers of the endpoint, or Jira.

On 2026-12-08 Codex reviewed the pull request. Each finding was checked in the same way.

| Finding | Evidence | Change |
| --- | --- | --- |
| The decoupling plan does not replace step 1.2. | That plan issues `by = system` to an active user with no activation record. | Note on the decoupling plan. |
| The grant query has a second caller. | `DatasetService.getApprovedDatasets`, `UserResource`. | Step 1.4 and its note. |
| The risks table named the wrong step for `exp`. | Step 1.6 limits the life of a visa. | The risks table. |
| Decision 0.3 blocked Phase 1, but Group A starts now. | The decision table and the Phase 1 text. | Decision 0.3, the Phase 1 text. |

## Out of Scope

- The Broker and Passport Issuer duties: the OpenID Provider, the `ga4gh_passport_v1` scope, user
  approval of claim release, the UserInfo Endpoint, and Token Exchange.
- Clearinghouse behavior in other systems.
- Removal of access that a Clearinghouse already gave.
- The Visa Access Token format. The AAI document proposes to remove it.
