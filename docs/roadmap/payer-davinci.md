# Roadmap: payer side and Da Vinci IGs (CMS-0057-F)

This is the source of truth for the payer work. The `roadmap-review` check (`.claude/skills/roadmap-review/SKILL.md`) judges every payer PR against this file. When scope changes, update this file in the same PR.

Related: [architecture](../11-payer-architecture.md) · [test strategy](../16-payer-test-strategy.md) · [ADRs](../adr/)

## 1. Why

The CMS Interoperability and Prior Authorization Final Rule (CMS-0057-F) asks impacted payers (Medicare Advantage, Medicaid, CHIP and QHPs on the federal exchange) for the following:

| Requirement | From |
|---|---|
| Prior auth decisions within **72 hours (expedited)** and **7 calendar days (standard)** | Jan 2026 |
| A **specific reason** for every denied prior auth | Jan 2026 |
| Public prior auth **metrics** | Mar 2026 |
| **Patient Access**, **Provider Access**, **Payer-to-Payer** and **Prior Authorization** FHIR APIs | Jan 2027 |

The HL7 Da Vinci Implementation Guides say how each API works in FHIR. This roadmap adds a payer to the project and connects it to the existing clinic, so the full prior auth and data exchange flows run end to end.

## 2. The IGs in plain terms

| IG | What problem it solves | Who calls whom | Key FHIR pieces |
|---|---|---|---|
| **HRex** (Health Record Exchange) | Shared building blocks for the other IGs | n/a | `$member-match`, common profiles |
| **CRD** (Coverage Requirements Discovery) | "Does this order need prior auth or paperwork?", answered while the clinician is ordering | EHR → payer via **CDS Hooks** | cards, `coverage-information` extension |
| **DTR** (Documentation Templates and Rules) | The payer's form, auto-filled from the chart | EHR fetches the form, fills it locally | `Questionnaire`, `$questionnaire-package`, `QuestionnaireResponse` |
| **PAS** (Prior Authorization Support) | Submit the prior auth and get a decision as FHIR, instead of fax, portal or X12 | EHR → payer | `Claim` (use = preauthorization), `$submit`, `$inquire`, `ClaimResponse` |
| **CDex** (Clinical Data Exchange) | Payer asks for more documents, provider sends attachments | Payer → EHR `Task`; EHR → payer `$submit-attachment` | `Task`, `DocumentReference` |
| **PDex** (Payer Data Exchange) | Share the data a payer holds | see below | US Core, `ExplanationOfBenefit` (with **CARIN Blue Button**), Bulk `$export`, `$member-match` |
| **ATR** (Member Attribution) | Which members belong to which provider | Payer maintains it | `Group` |
| **Plan-Net** | Public directory of in-network doctors and facilities | Anyone, no auth | `Practitioner(Role)`, `Organization`, `Location`, `InsurancePlan`, `Endpoint` |
| **US Drug Formulary** | Public list of covered drugs with tier and PA/step-therapy flags | Anyone, no auth | `InsurancePlan`, `Basic` (FormularyItem), `MedicationKnowledge` |
| **SMART App Launch / UDAP** | How apps and systems get tokens and scopes | n/a | `patient/*.r`, `system/*.c` |

The three PDex APIs differ in who asks:

- **Patient Access:** a member's app reads that member's own data.
- **Provider Access:** an in-network provider bulk-exports data for its attributed patients.
- **Payer-to-Payer:** a member's new payer pulls their history from the old payer, with consent.

PDex, Plan-Net and the other payer-facing IGs **are the API contract**. A member's phone app, the Inferno test kits or another payer must be able to call the payer with plain FHIR, without knowing our DTOs. That is why `payer-api` exposes real FHIR endpoints (ADR 0002), while `clinic-api` keeps its "JSON DTOs only" rule toward its own apps.

## 3. End-to-end goal

The roadmap is done when this journey runs as one `@journey @payer` Cucumber scenario, and the capability goals below each have passing tests.

**Prior auth journey (MRI lumbar spine):**

1. A clinician signs an MRI order. clinic-api calls the payer's CRD `order-sign` hook, and the order shows a **"Prior auth + documentation needed"** card.
2. The clinician opens the DTR form. clinic-api fetches `$questionnaire-package` and prefills answers from the chart; the clinician completes the rest.
3. The clinician submits the prior auth. clinic-api sends a PAS bundle to `Claim/$submit`, and the payer answers **pended**.
4. In payer-app, a reviewer sees the request in the queue with an **SLA countdown** and requests more documents. The payer sends a CDex `Task` to clinic-api.
5. The clinician attaches a note. clinic-api sends it with `Claim/$submit-attachment`, and the request goes back to the queue.
6. The reviewer **approves**. The decision is recorded with `Provenance`.
7. The payer's rest-hook notifies clinic-api, which calls `Claim/$inquire`. The clinician Inbox shows **"Approved, auth #…"**.
8. The patient opens patient-app → **My insurance** and sees the approved prior auth through the Patient Access API.

**Capability goals:**

- **Provider Access:** clinic-api bulk-exports attributed members from the payer and imports them with `Provenance`. Opted-out members are excluded.
- **Payer-to-Payer:** `$member-match` with consent returns the member, followed by a member-scoped export. Without consent the request is refused.
- **Plan-Net:** the clinician finds an in-network provider for a referral.
- **Formulary:** the medication dialog shows tier, PA flag and quantity limit for the patient's plan.
- **Conformance:** the Inferno Da Vinci test kits pass for CRD, DTR, PAS, PDex, Plan-Net and Formulary, or the remaining gaps are listed in `docs/16-payer-test-strategy.md`.

## 4. Non-functional requirements

Stories cite these by ID.

| ID | Requirement |
|---|---|
| **NFR-REG-1** | Every prior auth has a decision deadline: 72 h expedited, 7 days standard. It is computed with an injected `Clock`, and payer-app flags breaches. |
| **NFR-REG-2** | A denial cannot be saved without a reason code and reason text. |
| **NFR-REG-3** | Prior auth metrics: % approved, denied and pended, plus median decision time, per period. |
| **NFR-SEC-1** | Every interop call checks SMART scopes. A wrong or missing scope returns 403 as an `OperationOutcome`. |
| **NFR-SEC-2** | Patient Access only returns the member's own compartment. |
| **NFR-SEC-3** | Provider Access only returns attributed members and honors opt-out. |
| **NFR-SEC-4** | Payer-to-Payer requires the member's consent. |
| **NFR-SEC-5** | Webhooks between the services use a shared secret header. |
| **NFR-SEC-6** | No PHI in logs: log ids, not names, birth dates or member ids. |
| **NFR-AUD-1** | Every interop read or write writes a FHIR `AuditEvent`. |
| **NFR-AUD-2** | Every prior auth decision writes `Provenance`: who, when, why. |
| **NFR-REL-1** | `Claim/$submit` is idempotent on `Claim.identifier`. A repeated submit returns the first `ClaimResponse`. |
| **NFR-REL-2** | CRD calls time out after 2 s and **fail open**: the order is saved with a "coverage unknown" card. |
| **NFR-REL-3** | If a decision notification is lost, the client falls back to `$inquire` polling. |
| **NFR-CONF-1** | Every resource we build sets `meta.profile`. Golden fixtures pass the HL7 validator in CI. |
| **NFR-CONF-2** | Each IG epic ends with its Inferno test kit run. |
| **NFR-OBS-1** | Metrics for hook latency, decisions by outcome and decision time. Grafana gets a payer row and an SLA-breach alert. |

On the payer interop surface, error responses are FHIR `OperationOutcome`, as the IGs require. JSON endpoints in both APIs keep `{ "status", "message" }`.

## 5. Test data: one prior auth scenario per demo patient

Each of the 8 seed profiles owns one outcome, so every branch can be seeded and demoed. The journey e2e creates its own patient and MRI order and does not use these.

| Profile | Order (existing or new) | Coverage | Expected outcome |
|---|---|---|---|
| Priya Nair | CBC, Thyroid Panel (existing) | active | **No PA needed** (covered card) |
| Ramon Castillo | Continuous glucose monitor (new) | active | **Auto-approved**: DTR answers meet the criteria |
| Gerald Horton | Polysomnography (existing) | active | **Pended → docs requested (CDex) → approved** |
| Marcus Webb | Echocardiogram, urgent (existing) | active | **Expedited** (72 h clock) → approved |
| Sandra Okafor | MRI lumbar spine (new) | active | **Denied with reason**: under 6 weeks of conservative therapy |
| Tony Stark | Cardiac stress test (existing) | active | **Pended, SLA breached** (submission backdated) |
| Robert Osei | Emergency cardiac workup, stat (existing) | active | **No PA**: emergency services exempt |
| Aisha Chen | none | **inactive / not found** | CRD card "Coverage could not be verified" |

Data rules:

- All people and organizations are fictional. The payer is **Praxis Health Plan**.
- Member ids follow `PHP-#####`, and NPIs are fictional numbers that pass the NPI Luhn check.
- CPT is AMA-licensed: use only a handful of CPT codes and prefer HCPCS, LOINC and SNOMED.
- Dates are relative (`date-helpers.ts`).
- Seeds use identifier-based conditional creates so a rerun changes nothing.

## 6. Delivery plan

| Milestone | Epic | Outcome |
|---|---|---|
| M0 | E0 Foundations | infra, payer-api and payer-app skeletons, auth, provider prerequisites, test infra, this review pipeline |
| M1 | E1 Core data | members, coverage on both sides, coverage rules |
| M2 | E2 CRD | coverage cards on orders and appointments |
| M3 | E3 DTR | prefilled payer forms |
| M4 | E4 PAS + UM | submit, decide, notify: **the core demo** |
| M5 | E5 CDex | solicited and unsolicited attachments |
| M6 | E6 PDex | Patient Access, Provider Access, Payer-to-Payer |
| M7 | E7 Plan-Net + Formulary | public directory and drug lists |
| M8 | E8 Conformance + docs | Inferno, the journey e2e, Postman, docs, dashboards |
| M9 | E9 Conformance follow-ups | fixes for the conformance findings and cleanups after the roadmap stories |
| M10 | E10 UI refresh | the payer app in the clinician style, clinician Today, Schedule and Orders pages, and patient app fixes |

The critical path is M0 → M4. M5–M7 can then ship in any order. E8 stories run alongside the other epics, with S1 and S2 closing last.

**Schedule from 16 Nov 2026.** M0, M1 and E2-S1 are done. The rest runs in two weeks, in this order:

| Week | Dates | Stories |
|---|---|---|
| 1 | 16–22 Nov | E2-S3, E2-S4, E2-S2 → E3-S1, E3-S3, E3-S4, E3-S2 → E4-S1 to E4-S7 → E5 (S3 last) → E4-S8 → E8-S2 journey steps 1–7 (`Part of`); E8-S4 delivers `docs/12-prior-auth-crd-dtr-pas.md` and the README / `CLAUDE.md` payer sections at the end of the week (`Part of`) |
| 2 | 23–29 Nov | E8-S1 CRD, DTR and PAS kits (`Part of`) → E6-S1 to E6-S5 → E8-S2 step 8 (closes it) → rest of E8-S4 → E8-S3 → E7 → E8-S1 PDex, Plan-Net and Formulary kits (closes it) |

Dropped first if time runs short: E3-S5 (CQL), E6-S6 (Payer-to-Payer), E8-S5 (payer dashboard).

One story = one PR. A PR names its story in the `Roadmap story:` line of the PR template and closes the story's issue.

## 7. Backlog

Every story lists **AC** (acceptance criteria), **Tests** (required test levels from the test strategy), **Data** (fixtures and seed changes), **Refs** (NFRs and ADRs) and **Tasks**. The `roadmap-review` check treats AC, Tests and Data as *must* items.

Size: **S** ≤ 1 day, **M** 2–3 days, **L** 4–5 days.

### E0 · Foundations

#### E0-S1 · Payer architecture docs, ADRs and diagrams
Labels: `payer` `davinci` `documentation` · Size: S
- **AC**
  - [ ] `docs/11-payer-architecture.md`, `docs/16-payer-test-strategy.md` and ADRs 0001–0007 exist
  - [ ] PNG diagrams for the architecture, the prior auth sequence and the PDex flows, each rendered from a committed `.mmd` source
  - [ ] This roadmap exists, and `CLAUDE.md` points to it
- **Tests:** n/a (docs)
- **Data:** n/a
- **Refs:** all ADRs
- **Tasks**
  - [ ] Write the docs and ADRs
  - [ ] Render the diagrams

#### E0-S2 · Payer HAPI server in infra
Labels: `payer` `davinci` `infra` · Size: S
- **AC**
  - [ ] `docker compose -f infra/docker-compose.yml up -d` starts `hapi-fhir-payer` on 8081, backed by database `hapi_payer` in the existing Postgres
  - [ ] US Core plus the HRex, CRD, DTR, PAS, CDex, PDex, CARIN BB, Plan-Net, Formulary and ATR packages are loaded, each version pinned after checking packages.fhir.org
  - [ ] Bulk export, rest-hook subscriptions and request validation are enabled
  - [ ] The provider HAPI is unchanged
- **Tests:** compose healthcheck; a smoke script `GET :8081/fhir/StructureDefinition?url=<PAS Claim profile>` returns 1
- **Data:** Postgres init script for the second database
- **Refs:** ADR 0001, ADR 0003
- **Tasks**
  - [ ] Init script
  - [ ] Compose service + healthcheck
  - [ ] IG env vars
  - [ ] Document the pinned IG versions in `docs/11-payer-architecture.md`

#### E0-S3 · payer-api skeleton
Labels: `payer` `davinci` `backend` · Size: M
- **AC**
  - [ ] `payer-api/` is a Spring Boot 3.5 / Java 25 Maven project on port 9095, with the same `config/ security/ controller/ service/ mapper/ dto/ exception/` layout as clinic-api plus an `interop/` package
  - [ ] A HAPI plain-server `RestfulServer` is mounted at `/fhir`, and `GET /fhir/metadata` returns a CapabilityStatement listing the supported IGs
  - [ ] ArchUnit: `org.hl7.fhir.*` types are only allowed in `interop`, `mapper` and `service`; the `controller` and `dto` packages stay FHIR-free
  - [ ] Spotless, JaCoCo (90% line gate), actuator + Prometheus endpoint, Husky hook
  - [ ] `ci.yml` and `changed-areas.sh` build and test payer-api when it changes; Prometheus scrapes it
- **Tests:** unit, ArchUnit, interop server (`@SpringBootTest` + HAPI client against `/fhir/metadata`)
- **Data:** n/a
- **Refs:** ADR 0002, NFR-CONF-1
- **Tasks**
  - [ ] Maven project and `FhirConfig` pointing at 8081
  - [ ] `RestfulServer` registration
  - [ ] `ArchitectureTest`
  - [ ] CI wiring
  - [ ] Prometheus scrape job

#### E0-S4 · payer-api authentication and scopes
Labels: `payer` `davinci` `security` · Size: L
- **AC**
  - [ ] Staff login for `UM_REVIEWER` and `PAYER_ADMIN`, following clinic-api's JWT + `RolePermissions` pattern
  - [ ] `POST /oauth/token` with `client_credentials` for registered clients (`clinic-api` first) issues tokens with SMART v2 system scopes such as `system/Claim.c` and `system/Questionnaire.r`
  - [ ] Member tokens carry `patient/*.r` scopes and a `patient` claim
  - [ ] A `RestfulServer` interceptor enforces scopes on every operation (NFR-SEC-1) and keeps members inside their compartment (NFR-SEC-2)
  - [ ] `AuthorizationMatrixTest` covers every JSON endpoint and every interop operation
- **Tests:** unit, web slice, authorization matrix, interop server (a wrong scope gets 403; member A reading member B gets 403)
- **Data:** client registration and demo staff accounts in a dev-only config, never in production config
- **Refs:** ADR 0006, NFR-SEC-1, NFR-SEC-2
- **Tasks**
  - [ ] Token service and `/oauth/token`
  - [ ] Scope interceptor
  - [ ] Staff login
  - [ ] `docs/15-payer-auth.md`

#### E0-S5 · Provider data prerequisites in clinic-api
Labels: `payer` `davinci` `backend` · Size: L
- **AC**
  - [ ] `Coverage` and payer `Organization` endpoints (`POST/GET /api/coverages`, `?patientId=`) with `coverage:read` and `coverage:write` permissions, `@PreAuthorize` and matrix rows
  - [ ] `ServiceRequestRequest` takes an optional coding (`codeSystem` + `code`) next to the text, and `ServiceRequestMapper` writes `ServiceRequest.code.coding[0]`
  - [ ] Patients get an MRN identifier. Practitioner NPI is still optional at creation, but the PA submit (E4-S1) rejects orders without it.
  - [ ] Mappers set the US Core `meta.profile` on Patient, Practitioner, Encounter, Condition, ServiceRequest and Coverage
  - [ ] `/snapshot` includes the active coverage
  - [ ] Docs updated: `docs/02-api-design.md`, `docs/03-fhir-mapping.md`, `openapi.yaml`, `CLAUDE.md`
- **Tests:** unit (mappers), web slice, authorization matrix, golden-file output validated against US Core (`ig-validate`)
- **Data:** seed steps in `apps/seed-demo-data` for coverage; golden fixtures `fixtures/davinci/provider/*.json`
- **Refs:** ADR 0002, NFR-CONF-1
- **Tasks**
  - [ ] Coverage resource end to end
  - [ ] ServiceRequest coding
  - [ ] Profiles in mappers
  - [ ] Snapshot field

#### E0-S6 · Insurance in clinician-app
Labels: `payer` `davinci` `frontend` · Size: M
- **AC**
  - [ ] The patient dashboard shows a coverage card: payer, plan, member id, status
  - [ ] A dialog adds or edits coverage with reactive-form validation on blur
  - [ ] The empty state for patients without coverage
- **Tests:** frontend unit (Vitest, 90% lines), UI e2e scenario "add coverage"
- **Data:** uses the E0-S5 seed
- **Refs:** design system rules in `CLAUDE.md`
- **Tasks**
  - [ ] Coverage card
  - [ ] Coverage dialog
  - [ ] Service and specs

#### E0-S7 · payer-app skeleton
Labels: `payer` `davinci` `frontend` · Size: M
- **AC**
  - [ ] Nx app `apps/payer-app` (density −1, sidenav: Queue, Members, Directory, Metrics) with a dev proxy to 9095
  - [ ] Login through `provideAuth({...})` from `libs/auth`
  - [ ] `apps/payer-app-e2e` with Cypress + Cucumber, reusing `libs/e2e-support`
  - [ ] CI lints, tests and builds payer-app when it changes
- **Tests:** frontend unit, UI e2e "reviewer logs in and sees an empty queue"
- **Data:** demo reviewer account (dev-only)
- **Refs:** ADR 0006
- **Tasks**
  - [ ] Generate the apps
  - [ ] Shell and routes
  - [ ] Auth wiring
  - [ ] CI

#### E0-S8 · Payer test infrastructure
Labels: `payer` `davinci` `testing` · Size: M
- **AC**
  - [ ] `fixtures/davinci/{provider,crd,dtr,pas,cdex,pdex,plan-net,formulary}/` exist and are added as test resources in both Maven modules
  - [ ] A CI job `ig-validate` runs the HL7 `validator_cli.jar` (pinned, cached) with the pinned IG packages over the golden fixtures and over `target/fhir-out/**` written by mapper tests. Any error fails the job.
  - [ ] `e2e.yml` also starts the payer HAPI and payer-api and runs `payer-app-e2e`
  - [ ] `libs/e2e-support` cleanup tasks cover the payer HAPI
- **Tests:** the `ig-validate` job itself; a deliberately broken fixture makes it fail (checked once, not committed)
- **Data:** the first golden fixtures from the IG examples, adapted to the demo identities
- **Refs:** NFR-CONF-1, test strategy §3
- **Tasks**
  - [ ] Fixtures layout
  - [ ] Validator job
  - [ ] e2e workflow
  - [ ] Cleanup tasks

#### E0-S9 · Roadmap adherence review pipeline
Labels: `payer` `davinci` `ci` · Size: M
- **AC**
  - [ ] The `.claude/skills/roadmap-review/SKILL.md` skill scores a PR against its story's AC, Tests and Data, plus the ADRs, NFRs and the end-to-end goal
  - [ ] `.github/workflows/roadmap-review.yml` runs on payer paths, posts one sticky comment and fails on missing *must* items
  - [ ] `.github/scripts/roadmap-guard.sh` fails fast when a payer PR has no story or changes payer-api main code without tests
  - [ ] PR template with a `Roadmap story:` line
  - [ ] The skill treats the PR description and ticked issue boxes as claims and checks them against the diff
  - [ ] `.github/scripts/issue-sync-check.py` (workflow `issue-sync.yml`) fails a PR whose story issue isn't referenced, is closed, sits under the wrong epic or milestone, has AC that differ from this roadmap, or has unticked boxes when the PR closes it; editing the issue re-runs the check
  - [ ] `epic-progress.yml` closes an epic when its last story closes and reopens it when a story reopens
- **Tests:** the guard and the issue check are run locally against sample PR bodies and real issues; the skill is run locally against sample diffs, including one with false claims
- **Data:** n/a
- **Refs:** this file
- **Tasks**
  - [ ] Skill
  - [ ] Workflow
  - [ ] Guard
  - [ ] Marker argument in `review-state.sh`
  - [ ] PR template
  - [ ] Issue sync check and rerun workflow
  - [ ] Epic progress workflow

### E1 · Payer core data and member identity

#### E1-S1 · Payer seed data
Labels: `payer` `davinci` `testing` · Size: M
- **AC**
  - [ ] `payer-plans.feature` seeds Praxis Health Plan and two `InsurancePlan`s
  - [ ] `payer-members.feature` seeds a member `Patient` + `Coverage` in the payer HAPI and a matching `Coverage` in the provider HAPI for the 8 profiles. Aisha Chen gets inactive coverage (§5).
  - [ ] `world.ts` and `api-client.ts` support a second base URL and a token for payer-api
  - [ ] Running `npx nx run seed-demo-data:seed` twice changes nothing
- **Tests:** seed-demo-data unit tests (coverage gate), a seed rerun idempotency check
- **Data:** this story is the data
- **Refs:** §5 data rules
- **Tasks**
  - [ ] Features
  - [ ] Step definitions
  - [ ] api-client changes

#### E1-S2 · Coverage rules
Labels: `payer` `davinci` `backend` · Size: M
- **AC**
  - [ ] `payer-api/src/main/resources/coverage-rules.yaml` maps codes to `{paNeeded, docNeeded, questionnaire, autoApproveCriteria, emergencyExempt}` for the services in §5 plus MRI lumbar spine
  - [ ] `CoverageRuleService` loads and validates the file at startup; an invalid file fails startup with a clear message
  - [ ] Lookups by code system + code; an unknown code means "no PA needed"
- **Tests:** unit (table-driven, one row per §5 scenario)
- **Data:** `coverage-rules.yaml`
- **Refs:** ADR 0007
- **Tasks**
  - [ ] Rule model
  - [ ] Loader and validation
  - [ ] Table-driven tests

#### E1-S3 · Member search and detail
Labels: `payer` `davinci` `backend` `frontend` · Size: M
- **AC**
  - [ ] `GET /api/members?name=&memberId=` and `GET /api/members/{id}` return DTOs (coverage, plan, prior auth history)
  - [ ] payer-app Members page: search table with sort and paginator, plus a detail view
- **Tests:** unit, web slice, authorization matrix, frontend unit, UI e2e "find a member"
- **Data:** uses the E1-S1 seed
- **Refs:** ADR 0002
- **Tasks**
  - [ ] Service + mapper + DTOs
  - [ ] Controller
  - [ ] payer-app pages

### E2 · CRD (Coverage Requirements Discovery)

#### E2-S1 · CDS Hooks discovery, order-sign and order-select
Labels: `payer` `davinci` `crd` `backend` · Size: L
- **AC**
  - [ ] `GET /cds-services` lists the services with prefetch templates (patient, coverage, practitioner)
  - [ ] `POST /cds-services/{id}` for `order-sign` and `order-select` returns cards, plus a `systemAction` that adds the CRD `coverage-information` extension to the draft order (covered / PA needed / doc needed, coverage assertion id, questionnaire link)
  - [ ] If prefetch is missing, the service fetches the data through the FHIR server named in the hook request
  - [ ] Answers come from `CoverageRuleService`; inactive coverage gives a "could not verify" card
  - [ ] Hook latency is recorded as a metric
- **Tests:** unit, interop server (HTTP against `/cds-services`), contract (golden hook request and response), conformance (Inferno CRD, run in E8-S1)
- **Data:** `fixtures/davinci/crd/order-sign-request.json`, `order-sign-response-pa-needed.json`, `order-sign-response-covered.json`
- **Refs:** ADR 0007, NFR-SEC-1, NFR-AUD-1, NFR-OBS-1, NFR-CONF-2
- **Tasks**
  - [ ] Discovery
  - [ ] Hook handler
  - [ ] Prefetch fallback
  - [ ] Card + systemAction builder

#### E2-S2 · appointment-book, encounter-start and order-dispatch hooks
Labels: `payer` `davinci` `crd` `backend` · Size: M
- **AC**
  - [ ] All three hooks are listed in discovery and return CRD-conformant responses
- **Tests:** unit, contract (golden request/response per hook)
- **Data:** golden fixtures per hook
- **Refs:** NFR-CONF-1
- **Tasks**
  - [ ] Handlers
  - [ ] Fixtures

#### E2-S3 · CRD client in clinic-api
Labels: `payer` `davinci` `crd` `backend` · Size: M
- **AC**
  - [ ] `ServiceRequestService.createServiceRequest` and appointment creation call `order-sign` / `appointment-book` with the draft resource and the patient's coverage
  - [ ] The returned `coverage-information` extension is stored on the `ServiceRequest`, and `ServiceRequestResponse` exposes `coverage` and `cards[]` as DTOs
  - [ ] 2 s timeout and fail open (NFR-REL-2): the order is saved with a "coverage unknown" card
  - [ ] A `system` token from payer-api is used and cached until it expires
- **Tests:** unit, HTTP client (`MockRestServiceServer`: success, timeout, 5xx), contract (request equals the golden file)
- **Data:** reuses the E2-S1 fixtures
- **Refs:** NFR-REL-2, ADR 0006
- **Tasks**
  - [ ] `CrdClient`
  - [ ] Token client
  - [ ] Wire into the services
  - [ ] DTO fields

#### E2-S4 · CRD cards in the clinician order dialog
Labels: `payer` `davinci` `crd` `frontend` · Size: M
- **AC**
  - [ ] After saving, the order dialog and the order list show a status badge (covered / PA needed / doc needed / unknown) and the card text
  - [ ] A "Complete documentation" action is shown when documentation is needed
- **Tests:** frontend unit, UI e2e "MRI order shows PA needed"
- **Data:** uses the §5 seed
- **Refs:** design system rules
- **Tasks**
  - [ ] Card component
  - [ ] Badge mapping
  - [ ] Specs

### E3 · DTR (Documentation Templates and Rules)

#### E3-S1 · Questionnaires and $questionnaire-package
Labels: `payer` `davinci` `dtr` `backend` · Size: M
- **AC**
  - [ ] DTR Questionnaires for MRI lumbar spine, polysomnography, continuous glucose monitor and echocardiogram are stored in the payer HAPI
  - [ ] `Questionnaire/$questionnaire-package` returns a bundle with the Questionnaire and its Libraries and ValueSets for a given order and coverage
- **Tests:** unit, interop server, contract, conformance (Inferno DTR, payer side, run in E8-S1)
- **Data:** `fixtures/davinci/dtr/*.json`; `payer-questionnaires.feature`
- **Refs:** NFR-CONF-1, NFR-CONF-2
- **Tasks**
  - [ ] Author the Questionnaires
  - [ ] Operation provider
  - [ ] Seed feature

#### E3-S2 · Prepopulation with FHIRPath
Labels: `payer` `davinci` `dtr` `backend` · Size: L
- **AC**
  - [ ] clinic-api evaluates SDC `initialExpression` and `x-fhir-query` variables with the HAPI FHIRPath engine against the provider HAPI
  - [ ] At least 60% of MRI lumbar spine items are prefilled from the seeded chart. Prefilled answers carry an origin flag.
  - [ ] An expression error leaves the item empty and is logged without PHI
- **Tests:** unit (one test per expression type), contract (prefilled `QuestionnaireResponse` matches the golden file)
- **Data:** `fixtures/davinci/dtr/qr-mri-prefilled.json`
- **Refs:** ADR 0005, NFR-SEC-6
- **Tasks**
  - [ ] Expression evaluator
  - [ ] Variable resolution
  - [ ] Origin flags

#### E3-S3 · DTR service and form API
Labels: `payer` `davinci` `dtr` `backend` · Size: M
- **AC**
  - [ ] `GET /api/service-requests/{id}/documentation` returns a form DTO (items, answers, enableWhen, prefilled flags)
  - [ ] `PUT .../documentation` saves an `in-progress` response; `POST .../documentation/complete` validates required items and saves it as `completed`
  - [ ] The `QuestionnaireResponse` is stored in the provider HAPI and linked to the order
- **Tests:** unit, web slice, authorization matrix
- **Data:** reuses the E3-S1 and E3-S2 fixtures
- **Refs:** ADR 0002
- **Tasks**
  - [ ] `DtrService`
  - [ ] Form mapper
  - [ ] Controller

#### E3-S4 · Questionnaire renderer in clinician-app
Labels: `payer` `davinci` `dtr` `frontend` · Size: L
- **AC**
  - [ ] Renders `group`, `display`, `string`, `text`, `boolean`, `integer`, `decimal`, `date`, `choice` and `open-choice` items with Material reactive forms, plus simple `enableWhen`
  - [ ] Prefilled answers are marked, required items are validated, and the form can be saved and completed
  - [ ] Keyboard accessible, with labels for every control
- **Tests:** frontend unit driven by the real `fixtures/davinci/dtr` Questionnaires, UI e2e "complete MRI documentation"
- **Data:** reuses the DTR fixtures
- **Refs:** design system rules
- **Tasks**
  - [ ] Item components
  - [ ] enableWhen
  - [ ] Save and complete flow
  - [ ] Specs

#### E3-S5 · CQL prepopulation (stretch)
Labels: `payer` `davinci` `dtr` `backend` · Size: L
- **AC**
  - [ ] CQL Libraries from the package are evaluated with `cqf-fhir-cr`, and the result matches the FHIRPath answers for the MRI form
- **Tests:** unit, contract
- **Data:** CQL Library fixture
- **Refs:** ADR 0005
- **Tasks**
  - [ ] Dependency spike
  - [ ] Evaluator
  - [ ] Parity test

### E4 · PAS (Prior Authorization Support) and UM review

#### E4-S1 · PAS request bundle builder
Labels: `payer` `davinci` `pas` `backend` · Size: M
- **AC**
  - [ ] clinic-api builds a PAS request bundle: `Claim` (use `preauthorization`, priority from the order), Patient, Coverage, Practitioner (NPI required), Organization, ServiceRequest, the completed QuestionnaireResponse and the coverage assertion id
  - [ ] `Claim.identifier` is stable for one order, so resubmits are idempotent (NFR-REL-1)
  - [ ] Missing NPI or incomplete documentation gives a 400 with a clear message
- **Tests:** unit, contract (bundle equals `fixtures/davinci/pas/request-mri.json`), profile validation
- **Data:** `fixtures/davinci/pas/request-*.json`
- **Refs:** NFR-REL-1, NFR-CONF-1
- **Tasks**
  - [ ] Builder
  - [ ] Validation
  - [ ] Golden test

#### E4-S2 · Claim/$submit
Labels: `payer` `davinci` `pas` `backend` · Size: L
- **AC**
  - [ ] Validates the bundle with `$validate` against the PAS profiles and returns an `OperationOutcome` on errors
  - [ ] Idempotent on `Claim.identifier`
  - [ ] Stores the Claim and adjudicates with `CoverageRuleService` and the QuestionnaireResponse answers
  - [ ] Returns a `ClaimResponse` bundle: approved, denied (with a reason, NFR-REG-2) or pended, with a `preAuthRef`
  - [ ] Sets the decision deadline (NFR-REG-1) and writes an `AuditEvent` (NFR-AUD-1)
- **Tests:** unit (adjudication table for every §5 outcome, fixed `Clock`), interop server, contract (golden responses), conformance (Inferno PAS, run in E8-S1)
- **Data:** `fixtures/davinci/pas/response-{approved,denied,pended}.json`
- **Refs:** ADR 0003, ADR 0004, ADR 0007, NFR-REG-1, NFR-REG-2, NFR-REL-1, NFR-AUD-1, NFR-CONF-2
- **Tasks**
  - [ ] Operation provider
  - [ ] Idempotency lookup
  - [ ] Adjudicator
  - [ ] Response builder
  - [ ] Audit

#### E4-S3 · Claim/$inquire
Labels: `payer` `davinci` `pas` `backend` · Size: S
- **AC**
  - [ ] Returns the current `ClaimResponse` for a matching Claim (identifier + patient + provider), limited by scope
- **Tests:** unit, interop server, authorization matrix
- **Data:** golden inquire request and response
- **Refs:** NFR-SEC-1, NFR-REL-3
- **Tasks**
  - [ ] Operation provider
  - [ ] Fixtures

#### E4-S4 · Decision notification to the clinic
Labels: `payer` `davinci` `pas` `backend` · Size: M
- **AC**
  - [ ] A rest-hook `Subscription` on `ClaimResponse` in the payer HAPI calls a clinic-api webhook with a shared secret (NFR-SEC-5), following the `AlertController` pattern
  - [ ] On notify, clinic-api calls `$inquire`, updates its stored prior auth and raises an Inbox item through the existing `Notifier` path
  - [ ] A scheduled `$inquire` fallback covers lost notifications (NFR-REL-3)
- **Tests:** unit, web slice (wrong secret gets 401), HTTP client
- **Data:** n/a
- **Refs:** ADR 0003, NFR-SEC-5, NFR-REL-3
- **Tasks**
  - [ ] Subscription bootstrap
  - [ ] Webhook
  - [ ] Inquire job
  - [ ] Notifier wiring

#### E4-S5 · UM review queue in payer-app
Labels: `payer` `davinci` `pas` `frontend` `backend` · Size: M
- **AC**
  - [ ] `GET /api/prior-auths?status=pended` returns queue items with the deadline and time remaining
  - [ ] payer-app Queue: sorted by deadline, expedited first, with a breach flag (NFR-REG-1)
- **Tests:** unit (SLA calculator with a fixed `Clock`), web slice, frontend unit (sorting), UI e2e "pended request appears in the queue"
- **Data:** Tony Stark's backdated request shows as breached
- **Refs:** NFR-REG-1
- **Tasks**
  - [ ] Queue endpoint
  - [ ] Queue page
  - [ ] Specs

#### E4-S6 · Review and decision
Labels: `payer` `davinci` `pas` `frontend` `backend` · Size: L
- **AC**
  - [ ] The review screen shows claim lines, the QuestionnaireResponse answers, attachments and which rules matched
  - [ ] Approve, deny (reason code + text required, NFR-REG-2) or pend. The decision updates the `ClaimResponse` and writes `Provenance` (NFR-AUD-2).
  - [ ] Only `UM_REVIEWER` can decide
- **Tests:** unit, web slice, authorization matrix, frontend unit, UI e2e "approve" and "deny without reason is blocked"
- **Data:** uses the §5 seed
- **Refs:** NFR-REG-2, NFR-AUD-2
- **Tasks**
  - [ ] Decision endpoint
  - [ ] Review page
  - [ ] Provenance

#### E4-S7 · Prior auth status for clinicians
Labels: `payer` `davinci` `pas` `frontend` `backend` · Size: M
- **AC**
  - [ ] `POST /api/prior-auths` (submit for an order) and `GET /api/prior-auths?patientId=` in clinic-api, with `priorauth:read` and `priorauth:write` permissions
  - [ ] clinician-app shows the prior auth status per order (submitted / pended / approved with auth number / denied with reason) and Inbox entries for decisions
- **Tests:** unit, web slice, authorization matrix, frontend unit, UI e2e
- **Data:** uses the §5 seed
- **Refs:** ADR 0002
- **Tasks**
  - [ ] Endpoints
  - [ ] Status panel
  - [ ] Inbox items

#### E4-S8 · Prior auth metrics
Labels: `payer` `davinci` `pas` `backend` `frontend` `observability` · Size: S
- **AC**
  - [ ] `GET /api/metrics/prior-auth?period=` returns % approved, denied and pended plus the median decision time (NFR-REG-3)
  - [ ] The payer-app Metrics page and the Prometheus counters agree
- **Tests:** unit, web slice, frontend unit
- **Data:** uses the §5 seed
- **Refs:** NFR-REG-3, NFR-OBS-1
- **Tasks**
  - [ ] Aggregation
  - [ ] Page
  - [ ] Counters

### E5 · CDex (attachments)

#### E5-S1 · Payer requests documents
Labels: `payer` `davinci` `cdex` `backend` `frontend` · Size: M
- **AC**
  - [ ] "Request documents" in the payer-app review screen sends a CDex attachment-request `Task` to a new clinic-api `interop` endpoint `/fhir/Task`, authenticated with a system token
  - [ ] clinic-api stores the Task and shows it in the clinician Inbox; the prior auth status becomes "documents requested"
- **Tests:** unit, interop server, authorization matrix, ArchUnit (the clinic-api `interop` package is the only FHIR-facing endpoint), UI e2e
- **Data:** `fixtures/davinci/cdex/task-request.json`
- **Refs:** ADR 0002, NFR-SEC-1, NFR-AUD-1
- **Tasks**
  - [ ] Task builder (payer side)
  - [ ] clinic-api interop endpoint
  - [ ] Inbox item

#### E5-S2 · Clinician attaches documents
Labels: `payer` `davinci` `cdex` `backend` `frontend` · Size: M
- **AC**
  - [ ] The clinician picks DiagnosticReports or notes. clinic-api sends them with `Claim/$submit-attachment`, and payer-api links them to the Claim and puts it back in the queue.
- **Tests:** unit, interop server, contract, UI e2e
- **Data:** `fixtures/davinci/cdex/submit-attachment.json`
- **Refs:** NFR-CONF-1
- **Tasks**
  - [ ] Attachment picker
  - [ ] Operation client
  - [ ] Operation provider

#### E5-S3 · Unsolicited attachments on submit
Labels: `payer` `davinci` `cdex` `backend` `frontend` · Size: S
- **AC**
  - [ ] Documents can be attached at prior auth submit time and appear on the review screen
- **Tests:** unit, contract
- **Data:** golden fixture
- **Refs:** NFR-CONF-1
- **Tasks**
  - [ ] Submit dialog option
  - [ ] Payload

### E6 · PDex (Payer Data Exchange)

#### E6-S1 · Patient Access API
Labels: `payer` `davinci` `pdex` `backend` `security` · Size: L
- **AC**
  - [ ] Read and search of Patient, Coverage, ExplanationOfBenefit (CARIN BB), prior auths (PDex prior authorization profile), Encounter, Condition, Observation and MedicationDispense
  - [ ] Results are limited to the member's compartment (NFR-SEC-2), and each access writes an `AuditEvent`
  - [ ] The CapabilityStatement lists the profiles and the SMART configuration
- **Tests:** unit, interop server, authorization matrix (member A vs member B), conformance (Inferno PDex and CARIN BB, run in E8-S1)
- **Data:** `fixtures/davinci/pdex/*.json`
- **Refs:** NFR-SEC-2, NFR-AUD-1, NFR-CONF-2
- **Tasks**
  - [ ] Resource providers
  - [ ] Compartment filter
  - [ ] CapabilityStatement

#### E6-S2 · Claims history seed
Labels: `payer` `davinci` `pdex` `testing` · Size: S
- **AC**
  - [ ] `payer-claims-history.feature` loads EOBs for the 8 members, reusing the `Claim` and `ExplanationOfBenefit` entries from the Synthea bundles in `clinic-api/seed-data`, remapped to the payer member ids
- **Tests:** seed-demo-data unit tests, a rerun idempotency check
- **Data:** this story is the data
- **Refs:** §5 data rules
- **Tasks**
  - [ ] Remapper
  - [ ] Feature

#### E6-S3 · "My insurance" in patient-app
Labels: `payer` `davinci` `pdex` `frontend` `backend` · Size: M
- **AC**
  - [ ] A new tab shows the coverage card, the prior auth list with statuses, and claims
  - [ ] clinic-api reads them from payer-api with the member's token; the patient app never calls payer-api directly
- **Tests:** unit, web slice, authorization matrix (patient self-access only), frontend unit, UI e2e
- **Data:** uses the E6-S2 seed
- **Refs:** NFR-SEC-2
- **Tasks**
  - [ ] Member token exchange
  - [ ] Endpoints
  - [ ] Tab UI

#### E6-S4 · Member attribution and Provider Access export
Labels: `payer` `davinci` `pdex` `backend` `security` · Size: L
- **AC**
  - [ ] An ATR `Group` per in-network provider organization
  - [ ] `Group/{id}/$export` goes through HAPI bulk export. payer-api checks attribution and opt-out (NFR-SEC-3) and proxies the kick-off and status endpoints.
- **Tests:** unit, interop server, authorization matrix (an opted-out member is excluded)
- **Data:** `payer-attribution.feature` with one opted-out member
- **Refs:** ADR 0003, NFR-SEC-3
- **Tasks**
  - [ ] Group seed
  - [ ] Export proxy
  - [ ] Opt-out filter

#### E6-S5 · Import payer data into the clinic
Labels: `payer` `davinci` `pdex` `backend` `frontend` · Size: M
- **AC**
  - [ ] An admin action in clinic-api starts a Provider Access export, polls it, and imports the NDJSON into the provider HAPI with `Provenance`
  - [ ] Importing the same data twice creates no duplicates
- **Tests:** unit, HTTP client, contract (NDJSON fixture)
- **Data:** `fixtures/davinci/pdex/export-*.ndjson`
- **Refs:** NFR-AUD-2
- **Tasks**
  - [ ] Export client
  - [ ] Importer
  - [ ] Admin UI

#### E6-S6 · Payer-to-Payer
Labels: `payer` `davinci` `pdex` `backend` `security` · Size: L
- **AC**
  - [ ] HRex `Patient/$member-match` takes the member Patient, old and new Coverage and a Consent, and returns the member identifier
  - [ ] No consent returns 422 (NFR-SEC-4), and a member-scoped `$export` follows the match
  - [ ] Demoed with a second payer organization as the "new payer"
- **Tests:** unit, interop server, contract, conformance (Inferno PDex payer-to-payer, run in E8-S1)
- **Data:** `fixtures/davinci/pdex/member-match-*.json`, second payer seed
- **Refs:** NFR-SEC-4, NFR-CONF-2
- **Tasks**
  - [ ] Matcher
  - [ ] Consent check
  - [ ] Export

### E7 · Plan-Net and Formulary

#### E7-S1 · Plan-Net directory API
Labels: `payer` `davinci` `plan-net` `backend` · Size: M
- **AC**
  - [ ] Public, unauthenticated read and search of Practitioner, PractitionerRole, Organization, Location, HealthcareService, InsurancePlan and Endpoint, with the Plan-Net search parameters
  - [ ] The directory includes the clinic's own practitioners
- **Tests:** interop server, conformance (Inferno Plan-Net, run in E8-S1)
- **Data:** `payer-directory.feature`, `fixtures/davinci/plan-net/*.json`
- **Refs:** NFR-CONF-2
- **Tasks**
  - [ ] Public providers
  - [ ] Seed

#### E7-S2 · Directory screens
Labels: `payer` `davinci` `plan-net` `frontend` · Size: M
- **AC**
  - [ ] clinician-app "Find in-network provider" (specialty + location) for referrals
  - [ ] payer-app read-only directory view
- **Tests:** frontend unit, UI e2e
- **Data:** uses the E7-S1 seed
- **Refs:** design system rules
- **Tasks**
  - [ ] clinic-api lookup endpoint
  - [ ] Both screens

#### E7-S3 · Formulary API
Labels: `payer` `davinci` `formulary` `backend` · Size: M
- **AC**
  - [ ] Public search of the formulary `InsurancePlan`, FormularyItem `Basic` and `MedicationKnowledge`, with the Formulary IG search parameters
- **Tests:** interop server, conformance (Inferno Formulary, run in E8-S1)
- **Data:** `payer-formulary.feature`, covering the drugs in the seed profiles
- **Refs:** NFR-CONF-2
- **Tasks**
  - [ ] Public providers
  - [ ] Seed

#### E7-S4 · Formulary lookup when recording medications
Labels: `payer` `davinci` `formulary` `frontend` `backend` · Size: S
- **AC**
  - [ ] The medication dialog shows the tier, PA flag and quantity limit for the patient's plan, using a clinic-api JSON endpoint
- **Tests:** unit, web slice, frontend unit
- **Data:** uses the E7-S3 seed
- **Refs:** ADR 0002
- **Tasks**
  - [ ] Endpoint
  - [ ] Dialog hint

### E8 · Conformance, end-to-end tests and docs

#### E8-S1 · Inferno test kits
Labels: `payer` `davinci` `testing` · Size: M
- **AC**
  - [ ] `infra/inferno/` runs the Da Vinci CRD, DTR, PAS, PDex, Plan-Net and Formulary test kits against payer-api, with a runbook
  - [ ] A nightly workflow runs them and uploads the reports. Each failure is either fixed or filed as an issue and listed in the test strategy.
  - [ ] The CRD hooks also accept CDS Hooks client JWTs (trusted client JWKS) next to payer-api bearer tokens, so the Inferno CRD kit can call them; if not, the gap is filed and listed in the test strategy
- **Tests:** this story is the tests
- **Data:** n/a
- **Refs:** NFR-CONF-2
- **Tasks**
  - [ ] Compose file
  - [ ] Runbook
  - [ ] Nightly workflow

#### E8-S2 · Prior auth journey e2e
Labels: `payer` `davinci` `testing` · Size: L
- **AC**
  - [ ] One `@journey @payer` scenario runs the §3 journey across clinician-app, payer-app and patient-app, with shared steps in `libs/e2e-support`
  - [ ] It runs in `e2e.yml`
- **Tests:** this story is the test
- **Data:** the scenario creates its own patient and order
- **Refs:** §3
- **Tasks**
  - [ ] Feature file
  - [ ] Steps
  - [ ] CI

#### E8-S3 · Postman collections
Labels: `payer` `davinci` `testing` · Size: S
- **AC**
  - [ ] `payer-api/integration-tests/` has one collection per IG with example requests
- **Tests:** collections run green against the local stack
- **Data:** uses the seed
- **Refs:** n/a
- **Tasks**
  - [ ] Collections

#### E8-S4 · IG documentation
Labels: `payer` `davinci` `documentation` · Size: M
- **AC**
  - [ ] `docs/12-prior-auth-crd-dtr-pas.md`, `docs/13-payer-data-exchange-pdex.md`, `docs/14-directory-formulary.md`, `payer-api/openapi.yaml`
  - [ ] README, `CLAUDE.md` and `dev.sh` cover payer-api and payer-app
- **Tests:** n/a
- **Data:** n/a
- **Refs:** all ADRs
- **Tasks**
  - [ ] Docs
  - [ ] Scripts

#### E8-S5 · Payer dashboard and alerts
Labels: `payer` `davinci` `observability` · Size: S
- **AC**
  - [ ] Grafana gets a payer row (hook latency, decisions by outcome, decision time) and an alert for SLA breaches
- **Tests:** the dashboard JSON loads in the provisioned Grafana
- **Data:** n/a
- **Refs:** NFR-OBS-1
- **Tasks**
  - [ ] Panels
  - [ ] Alert rule

### E9 · Conformance follow-ups

#### E9-S1 · Fix Angular @for track expressions that rebuild or duplicate DOM
Labels: `frontend` `enhancement` · Size: S
- **AC**
  - [ ] No `NG0955` or `NG0956` in the browser console when you open a patient dashboard, save and complete DTR documentation, or open patient-app home
  - [ ] A: questionnaire controls track by `$index`; the timeline skeleton tracks by a unique key or `$index`
  - [ ] B: the patient-app home lists track by the DTO id
  - [ ] C: timeline observation rows use a unique key or `$index`
- **Tests:** existing unit specs for the touched components pass; new spec: `cp-questionnaire-items` re-rendered with a new form for the same items keeps the answer's DOM node
- **Data:** n/a
- **Refs:** n/a
- **Tasks**
  - [ ] Questionnaire controls and timeline skeleton keys
  - [ ] patient-app home list keys
  - [ ] Timeline observation row keys
  - [ ] `cp-questionnaire-items` spec

#### E9-S2 · Move payer conformance resources into one terminology folder
Labels: `payer` `enhancement` · Size: M
- **AC**
  - [ ] The payer's ValueSets, Questionnaires and Libraries live under `terminology/valuesets/`, `terminology/questionnaires/` and `terminology/libraries/` next to `terminology/codesystems/`, and the golden tests compare against one copy
  - [ ] One generic seed scenario loads every file under `terminology/` by id, and a rerun changes nothing
  - [ ] Both `./mvnw verify` runs, ig-validate and the seed run twice with the same counts pass; behaviour and validation are unchanged
- **Tests:** the golden fixture tests in clinic-api and payer-api, ig-validate, and the seed run twice
- **Data:** the resources move from `fixtures/davinci/dtr/` into `terminology/`; no content changes
- **Refs:** n/a
- **Tasks**
  - [ ] Move the ValueSets, Questionnaires and Libraries, or point the golden fixtures at the terminology files
  - [ ] Update the test resources in clinic-api and payer-api, `GoldenFixturesTest`, `.github/scripts/ig-validate.sh` and the seed (`payer.steps.ts`, `payer-questionnaires.feature`)
  - [ ] One generic seed scenario loads every file under `terminology/` by id
  - [ ] Update the `CLAUDE.md` repository layout, the fixtures README and the seed README
  - [ ] Gates pass: both `./mvnw verify` runs, ig-validate, seed twice

#### E9-S3 · CRD hook calls rejected with 401 or 403 write no AuditEvent
Labels: `bug` `security` `payer` `davinci` `backend` · Size: S
- **AC**
  - [ ] A POST to `/cds-services/{id}` rejected with 401 or 403 by the security filter chain writes an `AuditEvent` with outcome failure
  - [ ] The `AuditEvent` carries the client id when known and no PHI
- **Tests:** payer-api test for a 401 and a 403 hook call that asserts the `AuditEvent`, its outcome, client id and absence of PHI
- **Data:** n/a
- **Refs:** NFR-AUD-1, NFR-SEC-6
- **Tasks**
  - [ ] Audit rejected hook calls
  - [ ] Tests for 401 and 403

#### E9-S4 · Complete DTR questionnaire package conformance
Labels: `payer` `davinci` `backend` · Size: M
- **AC**
  - [ ] The CGM Questionnaire's diabetes types ValueSet resolves in the package and its expansion timestamp is current
  - [ ] A package request with an unknown member identifier returns 4xx with an OperationOutcome
  - [ ] The standard Questionnaire examples include the must-support elements the kit checks, including entry mode and conditional item expression examples
  - [ ] The package endpoint accepts a context-only request without an order or Questionnaire canonical
  - [ ] `Questionnaire/$log-questionnaire-errors` and its response match the DTR 2.2.0 definition and the advertised operation
  - [ ] The Questionnaire Operations group of the Inferno DTR Payer Server suite shows no failure for these items, apart from the two answer option elements that DTR 2.2.0 and R4 make invalid (E9-S14)
- **Tests:** payer-api tests for each AC; ig-validate on the changed fixtures; the Inferno DTR Payer Server suite rerun
- **Data:** updated Questionnaire and ValueSet fixtures and examples
- **Refs:** NFR-CONF-2; CQL and prepopulation findings stay in #80
- **Tasks**
  - [ ] ValueSet reference and expansion
  - [ ] Unknown member identifier response
  - [ ] Must-support examples
  - [ ] Context-only package retrieval
  - [ ] `$log-questionnaire-errors` check

#### E9-S5 · Complete CRD primary hook discovery configuration
Labels: `payer` `davinci` `backend` · Size: S
- **AC**
  - [ ] `GET /cds-services` publishes the configuration declaration the CRD test kit requires for each primary hook
  - [ ] The contract fixtures cover the discovery document
  - [ ] `crd_v221_discovery_configuration` passes in `python3 infra/inferno/run.py crd` on the synthetic development stack
- **Tests:** payer-api contract test for the discovery document; the Inferno CRD discovery group
- **Data:** updated discovery contract fixture
- **Refs:** NFR-CONF-2
- **Tasks**
  - [ ] Configuration options per primary hook
  - [ ] Contract fixtures
  - [ ] Inferno discovery rerun

#### E9-S6 · Conform payer SMART discovery and capability metadata
Labels: `payer` `davinci` `backend` · Size: M
- **AC**
  - [ ] The payer CapabilityStatement and `/.well-known/smart-configuration` describe only the implemented authorization endpoints and methods; the deprecated SMART `oauth-uris` extension is not published while no authorization endpoint exists
  - [ ] Base CapabilityStatement validation passes in the DTR discovery group; operations are declared only by the stories that implement them
  - [ ] Registered asymmetric clients authenticate with a signed assertion at the token endpoint alongside the existing client-secret flow
  - [ ] The advertised token endpoint authentication methods match the implemented token endpoint
- **Tests:** payer-api tests for discovery and the asymmetric client flow; ig-validate on the CapabilityStatement; the Inferno DTR discovery and SMART Backend Services groups
- **Data:** a registered asymmetric client in the dev seed
- **Refs:** NFR-CONF-2; [SMART App Launch STU2 conformance](https://hl7.org/fhir/smart-app-launch/STU2/conformance.html)
- **Tasks**
  - [ ] Align CapabilityStatement and smart-configuration
  - [ ] Asymmetric client registration and assertion check
  - [ ] Tests

#### E9-S7 · Support trusted CDS Hooks client JWTs in CRD
Labels: `payer` `davinci` `backend` · Size: M
- **AC**
  - [ ] Trusted CDS Hooks clients can be registered with their issuer and JWKS endpoint
  - [ ] A hook call's JWT is accepted only with a valid asymmetric signature, the exact service audience, an unexpired `exp` and an unused replay identifier
  - [ ] Signing keys are fetched only from the configured JWKS endpoint
  - [ ] The existing SMART bearer-token route still works, and both routes are verified against the CRD hook
- **Tests:** payer-api tests for each rejection reason and both routes; the Inferno CRD hook groups
- **Data:** a registered trusted client in the dev seed
- **Refs:** NFR-SEC-1; [CRD server kit setup](https://github.com/inferno-framework/davinci-crd-test-kit/wiki/Server-Instructions-v2.2.1#pre-execution-setup-and-required-information); [CDS Hooks authorization](https://cds-hooks.hl7.org/2.0/#trusting-cds-clients)
- **Tasks**
  - [ ] Trusted client registration
  - [ ] JWT verification
  - [ ] JWKS fetch restrictions
  - [ ] Tests for both routes

#### E9-S8 · Complete PAS Bundle references and client subscription conformance
Labels: `payer` `davinci` `backend` · Size: M
- **AC**
  - [ ] Absolute insurer references in request and response Bundles resolve to a Bundle entry whose `fullUrl` matches
  - [ ] Request fixture `fullUrl` values that use the `urn:uuid:` prefix carry valid UUIDs
  - [ ] A client can register its own subscription, and the Inferno PAS pended scenario completes with a final reviewer decision
  - [ ] The existing clinic notification subscription coverage still passes
- **Tests:** payer-api tests and ig-validate for the Bundle references; the Inferno PAS server suite with a client-managed subscription
- **Data:** corrected request and response Bundle fixtures
- **Refs:** NFR-CONF-2
- **Tasks**
  - [ ] Bundle reference packaging
  - [ ] Valid `urn:uuid:` fixtures
  - [ ] Client subscription registration
  - [ ] Inferno PAS rerun

#### E9-S9 · Declare and verify the US Drug Formulary server capability
Labels: `payer` `davinci` · Size: S
- **AC**
  - [ ] `CapabilityStatement.instantiates` declares the US Drug Formulary server canonical, and a test checks it
  - [ ] The Formulary 2.0.1 kit results for PayerInsurancePlan, FormularyItem and the missing PayerInsurancePlan examples are compared with the 2.1.0 profiles and the differences are listed in the conformance report
  - [ ] The current guide pins stay unchanged
- **Tests:** payer-api test for the declaration; the Inferno Formulary capability group
- **Data:** PayerInsurancePlan examples if the comparison shows they are missing
- **Refs:** NFR-CONF-2; [US Drug Formulary 2.1.0 conformance expectations](https://hl7.org/fhir/us/davinci-drug-formulary/STU2.1/confexpectations.html)
- **Tasks**
  - [ ] Declare the server canonical
  - [ ] Compare 2.0.1 kit results with 2.1.0
  - [ ] Report

#### E9-S10 · Complete Plan-Net chained search and example coverage
Labels: `payer` `davinci` · Size: M
- **AC**
  - [ ] The InsurancePlan owned-by and administered-by name chains and the OrganizationAffiliation organization and network chains return results from the seeded directory
  - [ ] The Location reverse-chain search through InsurancePlan coverage-area either returns results or is not advertised in the Plan-Net 1.2.0 CapabilityStatement
  - [ ] The seed provides the synthetic relationships and Must Support examples the suite reports missing, and Organization profile validation passes
  - [ ] Version-specific differences stay visible in the conformance reports
- **Tests:** payer-api tests for the supported query combinations; ig-validate on the examples; the Inferno Plan-Net Server suite
- **Data:** synthetic relationships and Must Support examples in the Plan-Net seed
- **Refs:** NFR-CONF-2; [Plan-Net 1.2.0 server CapabilityStatement](https://hl7.org/fhir/us/davinci-pdex-plan-net/STU1.2/CapabilityStatement-plan-net.html)
- **Tasks**
  - [ ] Chained searches
  - [ ] Location reverse chain
  - [ ] Seed relationships and examples
  - [ ] Conformance report notes

#### E9-S11 · Support member-scoped Patient Provenance reverse inclusion
Labels: `payer` `davinci` · Size: M
- **AC**
  - [ ] A Patient search with `_revinclude=Provenance:target` returns 200 with a member token and includes only Provenance for resources that token may read
  - [ ] The seed provides synthetic Provenance examples
  - [ ] The Inferno PDex Payer Server Patient group is rerun against the current US Core profiles, with enough synthetic Patient data to verify each US Core 3.1.1 must-support element
- **Tests:** payer-api tests for the reverse inclusion, including a member who must not see another member's Provenance; the Inferno PDex Patient group
- **Data:** synthetic Provenance and Patient must-support data
- **Refs:** NFR-SEC-6; [PDex 2.2.0 overview](https://hl7.org/fhir/us/davinci-pdex/STU2.2/overview.html)
- **Tasks**
  - [ ] Reverse inclusion with member scope
  - [ ] Provenance seed examples
  - [ ] Patient must-support data
  - [ ] Inferno Patient group rerun

#### E9-S12 · Verify Inferno TLS on the synthetic payer endpoint
Labels: `payer` `davinci` · Size: S
- **AC**
  - [ ] The conformance run creates a throwaway local CA and puts an HTTPS proxy that allows TLS 1.2 and later in front of payer-api
  - [ ] The Inferno container trusts that CA and certificate validation stays on
  - [ ] The Inferno CRD and PDex TLS version tests run against the HTTPS endpoint
  - [ ] No domain, account or secret is needed, the endpoints stay scoped to the conformance environment, and certificates are never committed
- **Tests:** the Inferno CRD and PDex TLS version tests against the HTTPS endpoint
- **Data:** n/a
- **Refs:** NFR-SEC-1; decision: local CA and proxy only, no domain, account or secret, certificate validation never disabled
- **Tasks**
  - [ ] Throwaway CA and HTTPS proxy
  - [ ] Inferno trust setup
  - [ ] Runbook update

#### E9-S13 · Implement DTR adaptive forms and ValueSet expansion on the payer
Labels: `payer` `davinci` `backend` · Size: M
- **AC**
  - [ ] payer-api implements `Questionnaire/$next-question` for adaptive Questionnaires and `ValueSet/$expand` on the payer FHIR endpoint, for system tokens only, with the same scopes as the DTR package
  - [ ] The CapabilityStatement declares `$next-question` and `$expand` only once they are implemented, and `ig-validate` still passes on it
  - [ ] An adaptive Questionnaire example and a ValueSet with an expansion are served from the payer HAPI so the operations return real data
  - [ ] The operation checks of the Inferno DTR Payer Server discovery group pass in `python3 infra/inferno/run.py dtr`
  - [ ] The Known conformance gaps row in `docs/16-payer-test-strategy.md` for these operations is removed
- **Tests:** payer-api interop tests for both operations (success, unknown Questionnaire or ValueSet, member token rejected) and the CapabilityStatement; ig-validate on the changed fixtures; the Inferno DTR discovery group rerun
- **Data:** an adaptive Questionnaire fixture and the ValueSet the expansion test uses
- **Refs:** NFR-CONF-2; [DTR 2.2.0 adaptive forms](https://hl7.org/fhir/us/davinci-dtr/2.2.0/en/adaptive-forms.html); [SDC `$next-question`](https://hl7.org/fhir/uv/sdc/STU3/OperationDefinition-Questionnaire-next-question.html); decision: operations are declared by the story that builds them (E9-S6)
- **Tasks**
  - [ ] `$next-question` provider and adaptive example
  - [ ] `$expand` provider
  - [ ] CapabilityStatement declarations
  - [ ] Inferno discovery rerun and gap row removal

#### E9-S14 · Render the DTR must-support Questionnaire elements in the clinic DTR client
Labels: `payer` `davinci` `backend` `frontend` · Size: L
- **AC**
  - [ ] The clinic DTR client (`DocumentationMapper`, `DtrService` and the clinician-app questionnaire form) evaluates and renders `enableWhenExpression`, `enableBehavior`, hidden and read-only items, prefixed items, `initial` values and the exclusive, reference and XHTML answer option values
  - [ ] The client renders and saves reference, attachment and quantity items, and applies calculated, candidate and context expressions, `alternativeExpression`, `lookupQuestionnaire` and `itemPopulationContext`
  - [ ] The client honours `signatureRequired` and `terminologyServer`
  - [ ] The four Questionnaires in `terminology/questionnaires/` include these elements where a form can use them, and `ig-validate` passes on them
  - [ ] The Questionnaire must-support tests of the Inferno DTR Payer Server suite pass, except the base test's checks for `rendering-xhtml` on `answerOption.value[x]` and for `answerOption.valueReference`, which DTR 2.2.0 and R4 make invalid in a Questionnaire; that conflict between the kit and the guides has its own Known conformance gaps row
  - [ ] The remaining acceptance criteria of #182 are met and its Known conformance gaps row in `docs/16-payer-test-strategy.md` is removed
- **Tests:** clinic-api tests for each element on the mapper, expression evaluation and save and complete paths; clinician-app specs for each rendered element; a clinician-app Cypress scenario that completes a form using the new elements; the Inferno DTR Payer Server Questionnaire must-support tests
- **Data:** updated Questionnaires in `terminology/questionnaires/` and the seed packages that load them
- **Refs:** NFR-CONF-2; [DTR 2.2.0 Questionnaire profile](https://hl7.org/fhir/us/davinci-dtr/2.2.0/en/StructureDefinition-dtr-questionnaire-r4.html); [SDC 3.0.0](https://hl7.org/fhir/uv/sdc/STU3/); the SDC rule that `enableWhenExpression` cannot sit next to `enableWhen` (`sdc-behave-2`) is why the forms could not use it before; completes the elements left open by E9-S4
- **Tasks**
  - [ ] Backend evaluation and mapping of the expression and behaviour elements
  - [ ] New item types and answer option values in the DTO and form
  - [ ] Signature and terminology server handling
  - [ ] Questionnaire updates and ig-validate
  - [ ] Cypress scenario and Inferno rerun

#### E9-S15 · Carry compiled ELM with the DTR CQL Libraries
Labels: `payer` `davinci` `backend` · Size: M
- **AC**
  - [ ] Each Library in `terminology/libraries/` carries a compiled ELM (`application/elm+json`) attachment alongside its `text/cql` attachment
  - [ ] A build or test step compiles the CQL and fails when an ELM attachment is missing or differs from the compiled output
  - [ ] clinic-api still evaluates the Libraries and its CQL parity tests pass
  - [ ] The CQL Library check of the Inferno DTR Payer Server suite passes, with CQL and ELM in each Library; the Questionnaire expression ELM check moves to E9-S19
  - [ ] ig-validate passes on the changed Libraries
- **Tests:** a payer-api or clinic-api test that compiles each Library's CQL and compares it with the stored ELM; the existing clinic-api CQL evaluation tests; ig-validate on the Libraries; the Inferno DTR Payer Server Library checks
- **Data:** updated `terminology/libraries/` Libraries with ELM
- **Refs:** NFR-CONF-2; [DTR 2.2.0 CQL Library profile](https://hl7.org/fhir/us/davinci-dtr/2.2.0/en/StructureDefinition-dtr-qpackage-library.html); [ADR 0005](adr/0005-prepopulation-fhirpath-first.md)
- **Tasks**
  - [ ] ELM generation for the four Libraries
  - [ ] Sync check in the build
  - [ ] Inferno Library checks rerun

#### E9-S16 · Add a catch-all error handler to payer-api
Labels: `payer` `davinci` `backend` · Size: S
- **AC**
  - [ ] An unexpected exception on a payer-api staff JSON endpoint returns 500 with `{ "status": 500, "message": <generic text> }` and the message does not contain the exception's message, class or stack trace
  - [ ] The exception and its stack trace are logged
  - [ ] FHIR interop endpoints under `/fhir` still return an OperationOutcome for errors, and CDS Hooks errors keep their existing shape
  - [ ] Existing handled exceptions keep their statuses and messages
- **Tests:** payer-api web slice test that an unexpected exception returns the generic 500 and logs it; the interop tests for OperationOutcome errors still pass
- **Data:** n/a
- **Refs:** NFR-SEC-6; the same behaviour as clinic-api's handler (#199)
- **Tasks**
  - [ ] Catch-all `Exception` handler
  - [ ] Tests

#### E9-S17 · Keep the HRex member-match consent fixture from expiring
Labels: `payer` `davinci` `chore` · Size: S
- **AC**
  - [ ] The Consent period end in the `$member-match` fixture `fixtures/davinci/pdex/member-match-in.json` and its copies in the Postman collection and the Inferno runner no longer falls on a past or near-term date, and it stays inside the HRex consent profile
  - [ ] The golden tests, the payer-api Payer-to-Payer tests and the HRex Postman collection pass
  - [ ] The "covers October 2026 to March 2027" wording in `docs/16-payer-test-strategy.md` is removed or updated
  - [ ] `ig-validate` passes on the fixture
- **Tests:** payer-api golden test with the fixture, the HRex Postman collection, the Inferno Payer-to-Payer member match run
- **Data:** updated `member-match-in.json` and the matching Postman bodies
- **Refs:** NFR-CONF-2; [HRex Consent profile](https://hl7.org/fhir/us/davinci-hrex/STU1.1/StructureDefinition-hrex-consent.html); `docs/16` rule for relative dates in test data
- **Tasks**
  - [ ] Fixture and Postman period end
  - [ ] Tests and docs wording

#### E9-S18 · Show the prior authorization decision deadline in the clinic and alert when it passes
Labels: `payer` `davinci` `backend` `frontend` · Size: M
- **AC**
  - [ ] A pended or documents-requested prior authorization shows its decision due time on the clinician care panel, and `GET /api/prior-auths?patientId=` returns it as `decisionDueAt`
  - [ ] The clinic computes the due time from the submitted Claim's `created` time and priority, 72 hours for expedited (`stat`) and 7 calendar days for standard, the same rule as payer-api's `SlaClock`
  - [ ] When a pended request passes its due time with no decision, the clinic raises one Inbox alert (FHIR `Flag` with Patient and Bundle references only), shown in the clinician Inbox with a "Decision overdue" badge
  - [ ] The overdue alert is not raised twice and is not raised once a decision has arrived
  - [ ] The care panel marks the order overdue after the due time
- **Tests:** clinic-api tests for the due time calculation (expedited, standard, records without a stored submission time), the overdue alert (raised once, not after a decision, raised while the payer is unreachable) and the response field; clinician-app specs for the care panel due and overdue markers and the Inbox badge; the clinician prior authorization Cypress feature with a backdated pended request
- **Data:** the seed submits Priya Nair's cardiac stress test through the clinic and backdates it 8 days at both ends, so its 7-day due time has passed; a rerun replaces it. The Cypress scenario backdates its own clinic submission record
- **Refs:** NFR-REG-1, NFR-SEC-6; [CMS-0057-F decision timeframes](https://www.federalregister.gov/documents/2024/02/08/2024-00895/medicare-and-medicaid-programs-patient-protection-and-affordable-care-act-advancing-interoperability-and-improving-prior-authorization-processes); [PAS 2.1.0 ClaimResponse profile](https://hl7.org/fhir/us/davinci-pas/STU2.1/StructureDefinition-profile-claimresponse.html); decision: the PAS ClaimResponse has no element for a decision due time, so the clinic computes it and nothing is added on the wire
- **Tasks**
  - [ ] Due time in `PriorAuthResponse`
  - [ ] Overdue alert from the decision refresh
  - [ ] Care panel due and overdue markers
  - [ ] Inbox "Decision overdue" badge
  - [ ] Cypress scenario and docs

#### E9-S19 · Carry compiled ELM on the DTR Questionnaire CQL expressions
Labels: `payer` `davinci` `backend` · Size: S
- **AC**
  - [ ] The payer HAPI accepts a DTR Questionnaire whose CQL expressions carry the DTR `alternativeExpression` extension with language `application/elm+json`, with request validation still on
  - [ ] Every CQL expression in `terminology/questionnaires/` carries the compiled JSON ELM of its statement in `alternativeExpression`, and `DtrLibraryElmTest` fails when it is missing or differs from the compiled CQL
  - [ ] The "Questionnaire expressions include compiled JSON ELM" check of the Inferno DTR Payer Server suite passes
  - [ ] ig-validate passes on the changed Questionnaires
- **Tests:** `DtrLibraryElmTest` extended to the Questionnaire expressions; the seed run twice against the payer HAPI; ig-validate on the Questionnaires; the Inferno DTR Payer Server ELM check
- **Data:** `terminology/questionnaires/` with ELM alternative expressions
- **Refs:** NFR-CONF-2; [DTR 2.2.0 Alternative Expression](https://hl7.org/fhir/us/davinci-dtr/2.2.0/en/StructureDefinition-alternativeExpression.html); E9-S14 needs it for the `alternativeExpression` must-support elements; decision (E9-S15): the payer HAPI 8.12.0 rejects `application/elm+json` because it checks `Expression.language` against the R4 core CodeSystem, and its built-in copy wins over a stored one, while the IG validator 6.10.4 accepts the extensible code
- **Tasks**
  - [ ] Payer HAPI accepts the ELM expression language (newer HAPI image or validator configuration)
  - [ ] ELM alternative expressions and the sync check
  - [ ] Inferno ELM check rerun

#### E9-S20 · Resolve the Inferno CRD appointment-book contained participant failures
Labels: `payer` `davinci` · Size: S
- **AC**
  - [ ] The cause of each failing check in the Inferno CRD Server appointment-book group (`crd_v221_service_response_validation`, `crd_v221_coverage_info_system_action_validation`) is identified as a payer, clinic, fixture or kit and validator problem
  - [ ] The appointment-book Coverage Information system action returns the request's Appointment, contained participants included, with only the coverage-information extension added (CRD 2.2.1 resp-37)
  - [ ] Every check that fails because of the payer, the clinic or the fixture passes in `python3 infra/inferno/run.py crd`, and its entry leaves `infra/inferno/known-failures.json`
  - [ ] Every check that still fails because of the kit or the validator keeps its entry with the precise reason and has a row in Known conformance gaps in `docs/16-payer-test-strategy.md` citing the source
  - [ ] No other CRD check changes result
- **Tests:** a payer-api interop test that the returned Appointment equals the request's apart from the coverage-information extension; ig-validate on changed fixtures; the Inferno CRD suite before and after
- **Data:** the CRD appointment-book request and response fixtures
- **Refs:** NFR-CONF-2; [CRD 2.2.1 Coverage Information](https://hl7.org/fhir/us/davinci-crd/2.2.1/en/cards.html#coverage-information-response-type); [CRD Appointment without Order profile](https://hl7.org/fhir/us/davinci-crd/2.2.1/en/StructureDefinition-profile-appointment-no-order.html); E9-S7; E9-S23
- **Tasks**
  - [ ] Root cause per check
  - [ ] Fixes or documented gaps
  - [ ] Inferno CRD rerun

#### E9-S21 · Clear the Inferno PDex member-match failures
Labels: `payer` `davinci` `backend` · Size: S
- **AC**
  - [ ] The cause of each failing check in the Inferno PDex member-match group (`pdex_coverage_to_link_minimal_validation`, `pdex_member_match_response_profile`, `pdex_member_match_identifier_to_id`) is identified as a product, fixture, runner or kit problem
  - [ ] Every check that fails because of the payer, the fixture or the runner passes in `python3 infra/inferno/run.py pdex`
  - [ ] Every check that still fails because of the kit has a row in Known conformance gaps in `docs/16-payer-test-strategy.md` with the reason
  - [ ] Partner payer tokens gain no access beyond what the HRex and PDex guides require
- **Tests:** a payer-api interop test for each product fix, written first; ig-validate on changed fixtures; the Inferno PDex suite rerun
- **Data:** the HRex member-match fixtures
- **Refs:** NFR-CONF-2; [HRex member match](https://hl7.org/fhir/us/davinci-hrex/OperationDefinition-member-match.html); E6-S6; E9-S17
- **Tasks**
  - [ ] Root cause per check
  - [ ] Fixes or documented gaps
  - [ ] Inferno PDex rerun

#### E9-S22 · Make the Inferno PAS result independent of a cold validator
Labels: `payer` `davinci` · Size: S
- **AC**
  - [ ] The cause of the 401 in the PAS approval group on a cold start is confirmed with evidence (token issue and expiry times against the request time)
  - [ ] On a freshly started stack with a cold validator, `python3 infra/inferno/run.py pas` passes every test on the first pass, three times in a row
  - [ ] The fix is in the conformance runner or its setup; the payer's client token lifetime and its token checks do not change
  - [ ] A PAS request with a missing or expired token still gets 401
- **Tests:** the Inferno PAS suite on three fresh cold starts; the existing payer-api token expiry tests stay green
- **Data:** none
- **Refs:** NFR-CONF-2; NFR-SEC-1; [Inferno runbook](https://github.com/samarthshubham/clinic-fhir-system/blob/main/infra/inferno/README.md); E9-S8; E9-S12
- **Tasks**
  - [ ] Confirm the cause
  - [ ] Runner or setup fix
  - [ ] Three cold-start runs
  - [ ] Runbook update

#### E9-S23 · Fail the nightly conformance run only on new Inferno failures
Labels: `payer` `davinci` · Size: S
- **AC**
  - [ ] A committed list names each known Inferno failure by kit and full test ID, with a reason and a link to its issue or its row in Known conformance gaps in `docs/16-payer-test-strategy.md`
  - [ ] The run passes when every failure is on the list, and fails when a test that is not on the list fails or errors
  - [ ] The run also fails when a listed test passes or no longer runs, so the list cannot go stale
  - [ ] An incomplete, empty or timed-out kit still fails the run; entries match exact test IDs only, with no wildcards and no kit-level or group-level entries
  - [ ] The run output and the uploaded reports show new, known and fixed failures separately for each kit
  - [ ] The Da Vinci conformance workflow is green on `main` with the list in place
- **Tests:** tests of the comparison for a known failure, a new failure, a fixed failure, a missing test, an error result and an incomplete kit; one full six-kit conformance run
- **Data:** the known failure list, taken from a full six-kit run on the then-current `main`
- **Refs:** NFR-CONF-2; [Inferno runbook](https://github.com/samarthshubham/clinic-fhir-system/blob/main/infra/inferno/README.md); E9-S22 first, so that the PAS result is stable
- **Tasks**
  - [ ] Known failure list with reasons and links
  - [ ] Comparison and output in the runner
  - [ ] Tests
  - [ ] Runbook and docs/16 update

#### E9-S24 · Run the adaptive DTR form in the nightly Inferno suite
Labels: `payer` `davinci` · Size: S
- **AC**
  - [ ] `python3 infra/inferno/run.py dtr` also requests the adaptive home oxygen form and completes it through `$next-question`, using synthetic answers
  - [ ] The kit's next-question and adaptive package checks run and pass; none of them is skipped
  - [ ] The results of the four standard order forms do not change
  - [ ] Every new check that fails has a row in Known conformance gaps in `docs/16-payer-test-strategy.md` with the reason and its issue
- **Tests:** the Inferno DTR suite before and after, compared test by test
- **Data:** the adaptive home oxygen form and its answers from E9-S13
- **Refs:** NFR-CONF-2; [DTR 2.2.0 adaptive forms](https://hl7.org/fhir/us/davinci-dtr/2.2.0/en/adaptive-forms.html); [Inferno runbook](https://github.com/samarthshubham/clinic-fhir-system/blob/main/infra/inferno/README.md); E9-S13 first; E9-S14 owns the adaptive must-support gap
- **Tasks**
  - [ ] Adaptive form request and answers in the runner
  - [ ] DTR suite comparison
  - [ ] Runbook and docs/16 update

#### E9-S25 · Let the home oxygen form complete without reviewer notes
Labels: `payer` `davinci` `backend` · Size: S
- **AC**
  - [ ] A test completes the form through `$next-question` without reviewer notes and validates the result; it fails before the fix
  - [ ] The `additional-notes` group is no longer required, and every other section keeps its rules
  - [ ] ig-validate passes on the changed Questionnaire and fixtures
  - [ ] The Inferno DTR results do not change
- **Tests:** a payer-api test that completes the adaptive form without reviewer notes and compares it with a golden QuestionnaireResponse, written first; ig-validate on the golden response and the Questionnaire; the Inferno DTR suite
- **Data:** `terminology/questionnaires/questionnaire-home-oxygen-questions.json`; a completed adaptive QuestionnaireResponse fixture without notes
- **Refs:** NFR-CONF-1; NFR-CONF-2; [DTR 2.2.0 adaptive forms](https://hl7.org/fhir/us/davinci-dtr/2.2.0/en/adaptive-forms.html); E9-S13
- **Tasks**
  - [ ] Failing test and golden response
  - [ ] Make the `additional-notes` group optional
  - [ ] Inferno DTR comparison

#### E9-S26 · Seed the Plan-Net directory data the chain searches need
Labels: `payer` `davinci` · Size: S
- **AC**
  - [ ] The Plan-Net seed adds an Organization hierarchy (`partOf`) and a typed parent Location with a managing organization, conformant to Plan-Net 1.1.0 and passing ig-validate
  - [ ] The seed stays idempotent (two runs, same counts)
  - [ ] `python3 infra/inferno/run.py plan-net` (or the conformance workflow on the branch) passes the chain checks that failed for these reasons, and their entries are removed from `infra/inferno/known-failures.json`; no new failure appears
  - [ ] Any entry that still fails for another reason keeps a correct reason
- **Tests:** payer-api directory reads of the new fixtures; seed checks of the `partof` chain searches; ig-validate on the fixtures; the Inferno Plan-Net Server suite before and after
- **Data:** a parent Organization and a campus Location in the Plan-Net seed
- **Refs:** NFR-CONF-2; [Plan-Net Organization profile](https://hl7.org/fhir/us/davinci-pdex-plan-net/STU1.2/StructureDefinition-plannet-Organization.html); [Plan-Net Location profile](https://hl7.org/fhir/us/davinci-pdex-plan-net/STU1.2/StructureDefinition-plannet-Location.html); E9-S10
- **Tasks**
  - [ ] Organization hierarchy and parent Location
  - [ ] Known failure list
  - [ ] docs/16 update

#### E9-S27 · Give the Plan-Net Organizations and Network their directory Endpoint
Labels: `payer` `davinci` · Size: S
- **AC**
  - [ ] Praxis Clinic and the Network carry `endpoint` → the directory Endpoint, conformant to Plan-Net 1.2.0 and passing ig-validate; the Endpoint keeps `managingOrganization` → Praxis Clinic
  - [ ] The seed loads the directory into an empty payer HAPI and into a seeded one without a reference error, and stays idempotent (two runs, same counts)
  - [ ] The two forward-chain failures (`forward_chain_organization_endpoint_organization_search_test`, `forward_chain_network_endpoint_organization_search_test`) and the four endpoint search skips (`organization_endpoint_search_test`, `include_organization_organization_endpoint_search_test`, `network_endpoint_search_test`, `include_network_organization_endpoint_search_test`) pass in `python3 infra/inferno/run.py plan-net`, their entries leave `infra/inferno/known-failures.json`, and no new failure appears
  - [ ] Entries that still fail or skip for another reason (Network must-support, which also needs the `telecom` Plan-Net 1.2.0 forbids; Organization must-support, which also needs `address.text`) keep a correct reason
  - [ ] The "reference cycle" row in Known conformance gaps in `docs/16-payer-test-strategy.md` is removed or rewritten
- **Tests:** a seed test for loading the Organization and Endpoint cycle into an empty server; a payer-api directory search test for `Organization?endpoint` and `Organization?endpoint.organization`; ig-validate on `fixtures/davinci/plan-net`; the Inferno Plan-Net suite before and after
- **Data:** `fixtures/davinci/plan-net/organization-clinic.json`, `organization-network.json`, `endpoint.json`; the payer directory seed feature
- **Refs:** NFR-CONF-2; [Plan-Net 1.2.0 Organization](https://hl7.org/fhir/us/davinci-pdex-plan-net/STU1.2/StructureDefinition-plannet-Organization.html); [Plan-Net 1.2.0 Endpoint](https://hl7.org/fhir/us/davinci-pdex-plan-net/STU1.2/StructureDefinition-plannet-Endpoint.html); E9-S10; E9-S26
- **Tasks**
  - [ ] Fixtures: `endpoint` on the clinic and the Network
  - [ ] Seed: load order or transaction that survives an empty server, idempotent
  - [ ] Tests, Inferno run, known-failures and docs/16

#### E9-S28 · Send a conformant CRD appointment-book Appointment from clinic-api
Labels: `payer` `davinci` `backend` · Size: S
- **AC**
  - [ ] The appointment-book request clinic-api sends conforms to the CRD 2.2.1 Appointment profile (participant slices, `PPRF` on the primary performer) and passes ig-validate
  - [ ] A test validates the request built from `AppointmentMapper` output, not only the fixture
  - [ ] The stored clinic Appointment and the existing schedule and appointment APIs keep working
- **Tests:** a clinic-api contract test that builds the hook request from `AppointmentMapper` output, with and without a practitioner, and compares it with a golden request that ig-validate checks; the existing appointment, schedule and CRD tests; the Inferno CRD suite before and after
- **Data:** the CRD appointment-book request and response fixtures
- **Refs:** NFR-CONF-1; NFR-CONF-2; [CRD 2.2.1 Appointment without Order profile](https://hl7.org/fhir/us/davinci-crd/2.2.1/en/StructureDefinition-profile-appointment-no-order.html); [CRD appointment-book](https://hl7.org/fhir/us/davinci-crd/2.2.1/en/hooks.html#appointment-book); E9-S20
- **Tasks**
  - [ ] Participant types and contained participants in the hook request
  - [ ] Golden requests from mapper output
  - [ ] Inferno CRD comparison and mapping doc

#### E9-S29 · Fill the last Plan-Net must-support gaps in the directory data
Labels: `payer` `davinci` · Size: S
- **AC**
  - [ ] The cause and the conformant fix of each skip is decided from the Plan-Net 1.2.0 profiles, the kit source and the HAPI search behaviour, and recorded in the PR (Decision lines)
  - [ ] Organizations carry `address.text` in a form that keeps `Organization?address` and the address chain searches passing, or the entry keeps a corrected reason if no conformant form exists
  - [ ] `Practitioner.qualification.issuer` (and the PractitionerRole qualification `issuer` extension) resolve to a directory Organization of a Plan-Net type, with fictional names in the project's namespace, or the entry keeps a corrected reason if Plan-Net forbids it
  - [ ] Fixtures pass ig-validate, the seed loads into an empty and a seeded payer HAPI and stays idempotent (two runs, same counts)
  - [ ] `python3 infra/inferno/run.py plan-net` shows the fixed checks passing, their entries leave `infra/inferno/known-failures.json`, and no new failure appears; docs/16 §4 rows are updated
- **Tests:** ig-validate on `fixtures/davinci/plan-net`; a payer-api directory test for the address search with `address.text` present and for issuer resolution; the Inferno Plan-Net suite before and after
- **Data:** `fixtures/davinci/plan-net/organization-*.json`, `practitioner.json`, `practitioner-role-*.json`, and any new issuer Organization; the directory seed transaction
- **Refs:** NFR-CONF-2; [Plan-Net 1.2.0 Organization](https://hl7.org/fhir/us/davinci-pdex-plan-net/STU1.2/StructureDefinition-plannet-Organization.html); [Plan-Net 1.2.0 Practitioner](https://hl7.org/fhir/us/davinci-pdex-plan-net/STU1.2/StructureDefinition-plannet-Practitioner.html); E9-S10; E9-S26; E9-S27
- **Tasks**
  - [ ] `address.text` without breaking the address searches
  - [ ] Resolvable qualification issuers
  - [ ] Tests, Inferno run, known-failures and docs/16

#### E9-S30 · Write the remaining DTR Questionnaire expressions in CQL
Labels: `payer` `davinci` · Size: M

- **AC**
  - [ ] The MRI (10), echocardiogram (2) and polysomnography (3) FHIRPath expressions are CQL statements in their Libraries, with compiled ELM, unless DTR 2.2.0 explicitly allows FHIRPath for that expression type (then the PR cites the IG text)
  - [ ] Prefill, calculated answers, candidate options and `enableWhenExpression` give the same results as before for the seeded demo patients (parity tests per form)
  - [ ] Live evaluation (`POST …/documentation/evaluate`, save, complete) still works with expressions over the answers so far
  - [ ] Libraries declare their `dataRequirement`s; clinic-api reads no resource type the form does not name
  - [ ] Questionnaires and Libraries pass ig-validate and load into the payer HAPI; `DtrLibraryElmTest` stays green
  - [ ] `dtr_v220_payer_questionnaire_expression_language` passes in `python3 infra/inferno/run.py dtr`, its entry leaves `known-failures.json`, and no new DTR failure appears
  - [ ] ADR 0005 has the update section above
- **Tests:** clinic-api parity tests per form (FHIRPath answers vs CQL answers); evaluate/save/complete tests for the calculated items; ig-validate on `terminology/questionnaires` and `terminology/libraries`; clinician DTR e2e features; the Inferno DTR suite before and after
- **Data:** `terminology/questionnaires/questionnaire-{mri-lumbar-spine,echocardiogram,polysomnography}.json`, `terminology/libraries/library-*.json`
- **Refs:** NFR-CONF-2; ADR 0005; DTR 2.2.0 Questionnaire profiles and CQL guidance; E3-S5; E9-S14; E9-S15; E9-S19
- **Tasks**
  - [ ] Confirm per expression type what DTR 2.2.0 requires
  - [ ] CQL statements + ELM per form
  - [ ] QuestionnaireResponse parameter for answer-based expressions
  - [ ] Parity tests, e2e, Inferno, ADR

#### E9-S31 · Send the booking user as userId on CRD appointment-book
Labels: `payer` `davinci` · Size: S
- **AC**
  - [ ] Every `appointment-book` request clinic-api sends carries `context.userId` for the user who books the appointment (`Practitioner/{id}` or `PractitionerRole/{id}` per the CDS Hooks and CRD rules), including bookings without a practitioner, and `prefetch.practitioner` is that resource
  - [ ] A login with no Practitioner record sends no hook request, and the booking is still saved
  - [ ] A test covers the hook context for bookings with and without a practitioner, including a front-desk user
  - [ ] No other CRD hook request or Inferno CRD result changes
- **Tests:** clinic-api contract tests that compare the appointment-book request, with and without a practitioner, with golden requests that ig-validate checks; service and controller tests for the booking user; the existing appointment and CRD tests; the Inferno CRD suite
- **Data:** the CRD appointment-book request fixtures
- **Refs:** NFR-CONF-1; NFR-CONF-2; [CDS Hooks appointment-book](https://cds-hooks.hl7.org/hooks/appointment-book/STU1/appointment-book/); [CRD appointment-book](https://hl7.org/fhir/us/davinci-crd/2.2.1/en/hooks.html#appointment-book); E9-S28
- **Tasks**
  - [ ] `context.userId` and `prefetch.practitioner` from the booking user's Practitioner
  - [ ] Golden requests and tests
  - [ ] Inferno CRD run and mapping doc

### E10 · UI refresh

The three apps get the approved desired screens: the payer app moves to the clinician app's look with the azure accent, the clinician app gets targeted fixes plus new Today, Schedule and Orders pages, and the patient app gets small fixes. Every story keeps what already works: existing routes, controls, states and tests stay, API changes are additive, and new features are built end to end with seed data. Care team messaging is a separate epic outside this roadmap.

#### E10-S1 · Move the payer app to the clinician app's top bar and login
Labels: `payer` `frontend` · Size: M
- **AC**
  - [ ] payer-app replaces the side navigation with a 48 px top bar built like the clinician `cp-topbar`: shield brand mark with "Praxis / Health Plan", nav links Queue (with the pended count), Members, Directory and Metrics, theme toggle, user name and title, and Sign out
  - [ ] Pages sit on `--px-bg` in light and dark, cards use `--px-surface` with the `--px-border` border, and the accent stays Material azure
  - [ ] The login page is a centred card with the brand, "Sign in", Username, Password and Sign in, plus the development-only quick login buttons Reviewer and Payer admin; the production build still has no quick login
  - [ ] Every existing route, guard, the skip link, keyboard navigation and `aria-current` on the active nav link keep working
- **Tests:** payer-app specs for the top bar (active link, pended count, theme toggle, sign out) and the login page; the payer-app Cypress login, queue, members and directory features pass unchanged
- **Data:** none
- **Refs:** docs/08-design-system.md; decision: the top bar is built in payer-app from the clinician `cp-topbar` structure, because `libs/ui` does not exist yet
- **Tasks**
  - [ ] Top bar shell and routes
  - [ ] Page background and card tokens
  - [ ] Login card
  - [ ] Specs, Cypress and screenshots

#### E10-S2 · Send the order's name on PAS claim lines
Labels: `payer` `davinci` `pas` `backend` · Size: S
- **AC**
  - [ ] The clinic's `PasBundleBuilder` sets `Claim.item.productOrService.text` from the order's display text and keeps the coding unchanged
  - [ ] For new submissions the payer queue, the review claim lines, the member prior authorization history and the patient's My insurance cards show the service name, for example "Cardiac stress test"
  - [ ] Requests stored before the change still show their code through the existing fallback, with no migration
  - [ ] Submitted PAS bundles still pass `ig-validate` and the payer's `$submit` validation
- **Tests:** a `PasBundleBuilder` test for the item text; payer mapper tests for queue and member history with and without text; the cross-app prior authorization journey checks the service name in the payer queue
- **Data:** the seed's rerun resubmits each demo prior authorization, so the demo shows names
- **Refs:** [PAS 2.1.0 Claim profile](https://hl7.org/fhir/us/davinci-pas/STU2.1/StructureDefinition-profile-claim.html); the golden fixture `fixtures/davinci/pas/request-cardiac-stress-test.json` already carries the text
- **Tasks**
  - [ ] Item text in `PasBundleBuilder`
  - [ ] Mapper tests on both sides
  - [ ] Journey assertion

#### E10-S3 · Restyle the payer review queue and metrics and add the decided list
Labels: `payer` `frontend` `backend` · Size: M
- **AC**
  - [ ] The queue page shows a title row with "N pending · N past deadline" and filter pills Pended, Expedited and Decided; Pended is the default and Expedited filters the pended list
  - [ ] Queue rows show the member (initials, name, member ID), the service name with "code system and code · PA reference" below it, the provider, the priority, the decision deadline (oldest first) and the time remaining with a Breached chip when past due; a row opens the review
  - [ ] `GET /api/prior-auths?status=decided` returns approved and denied requests newest first with their outcome and decision time; `status=pended` behaves as before; queue items gain `serviceCode`, `providerName`, `outcome` and `decidedAt`
  - [ ] Metrics shows the 7d, 30d and 90d periods as pills, four tiles (Approved, Denied, Pended as a percentage with "n of N", and Median decision time) with the value as the largest text, and the outcome mix bar with its legend
  - [ ] Loading, empty and error states on both pages keep their current messages and retry buttons
- **Tests:** payer-api tests for the decided list and the new queue fields; payer-app specs for the pills, Expedited filter, row content and metrics tiles; the payer-app Cypress queue feature covers the Decided pill
- **Data:** the seed's approved request (Ramon Castillo's glucose monitor) appears under Decided; Tony Stark's request stays pended
- **Refs:** docs/08-design-system.md
- **Tasks**
  - [ ] Decided list and new queue fields
  - [ ] Queue page
  - [ ] Metrics page
  - [ ] Specs, Cypress and screenshots

#### E10-S4 · Add the member header to the payer prior authorization review
Labels: `payer` `frontend` `backend` · Size: M
- **AC**
  - [ ] `GET /api/prior-auths/{claimId}` adds `member` (payer Patient id, member ID, name, date of birth, plan name, coverage status), `decisionDeadline` and `breached`, with the existing fields unchanged
  - [ ] The review page shows the back link, a member header card (initials, name linked to the member detail, member ID, date of birth, plan, coverage chip, PA reference, status chips) and the disposition with the deadline
  - [ ] Below it, the claim lines and rules, questionnaire answers and attachments cards sit on the left and the Decision card on the right, with Approve, Deny, Pend and Request documents as a button group; Deny shows Reason code and Reason text
  - [ ] Every existing decision rule, validation message, confirmation and the document request behaviour work as before
- **Tests:** payer-api tests for the member and deadline fields (member found, member missing); payer-app specs for the header and each decision path; the payer-app Cypress queue feature opens a review and records a decision
- **Data:** none beyond the seeded pended requests
- **Refs:** NFR-SEC-6 (the review shows only data the payer already holds)
- **Tasks**
  - [ ] Member and deadline fields
  - [ ] Header card and layout
  - [ ] Specs, Cypress and screenshots

#### E10-S5 · Restyle payer members, member detail and directory, and show the real prior authorization decision
Labels: `payer` `frontend` `backend` · Size: M
- **AC**
  - [ ] Member search shows a search card (Name, Member ID, Search, Clear), the sortable table (Member ID, Name, Date of birth, Plan, Coverage chip), the paginator and an "N members" count
  - [ ] Member detail shows the back link, a header (initials, name, member ID, gender, date of birth), a Coverage card (plan and type, payer, relationship, period, status chip) and the prior authorization history (Submitted, Service name with code, Status, Decision, Auth number)
  - [ ] `PriorAuthSummary` gains `decision` from the PAS review action (A1 approved, A3 denied, A4 pended, otherwise null); the history shows it instead of `outcome`, which stays in the response unchanged
  - [ ] The directory shows a title with "Published Plan-Net network", the search card (Specialty, City, Search), the result count and provider cards (name, specialty, organization, location and address, In network chip), keeping the empty state
- **Tests:** a payer-api mapper test for each review action; payer-app specs for the three pages; the payer-app Cypress members and directory features pass with the new layout
- **Data:** none
- **Refs:** [PAS review action codes](https://hl7.org/fhir/us/davinci-pas/STU2.1/ValueSet-X12278ReviewDecisionReasonCode.html); decision: `outcome` keeps its FHIR meaning (processing complete), so the review decision is a new field
- **Tasks**
  - [ ] `decision` field
  - [ ] Member search and detail
  - [ ] Directory
  - [ ] Specs, Cypress and screenshots

#### E10-S6 · Remove the PDex prior authorization record a seed rerun leaves behind
Labels: `payer` `pdex` `bug` · Size: S
- **AC**
  - [ ] When the seed replaces a member's prior authorization, it also deletes the PDex prior authorization ExplanationOfBenefit of the replaced request, found by its `preAuthRef`
  - [ ] The seed deletes the member's prior authorization ExplanationOfBenefits whose `preAuthRef` matches no ClaimResponse, so stacks seeded before this fix are cleaned
  - [ ] After two seed runs Priya Nair's My insurance shows one cardiac stress test request
- **Tests:** seed-demo-data unit tests for the stale-record cleanup; running the seed twice leaves one prior authorization ExplanationOfBenefit per seeded request
- **Data:** none
- **Refs:** [PDex Prior Authorization profile](https://hl7.org/fhir/us/davinci-pdex/STU2.1/StructureDefinition-pdex-priorauthorization.html); cause: `PdexPriorAuthorization` links the ExplanationOfBenefit to the request only by identifier and `preAuthRef`, so the seed's `_cascade=delete` of the stale Claim misses it
- **Tasks**
  - [ ] Delete the replaced request's ExplanationOfBenefit
  - [ ] Clean orphans
  - [ ] Unit tests and a double seed run

#### E10-S7 · Let goals say whether the target is a minimum or a maximum
Labels: `backend` `frontend` · Size: M
- **AC**
  - [ ] `GoalRequest` and `GoalResponse` gain an optional `targetComparator` (`<`, `<=`, `>=`, `>`), stored in `Goal.target[0].detailQuantity.comparator`
  - [ ] Goal progress is on track when the latest value meets the comparator; goals without one keep today's rule (value at or below the target)
  - [ ] For `>=` and `>` goals the percentage is the latest value over the target, capped at 100; `<=` and unset goals keep today's calculation
  - [ ] The dashboard care plan shows "latest → target" with the comparator and an On track or Off track chip; goals without a measure show no chip
- **Tests:** `DashboardService` and `GoalMapper` tests for each comparator, the unset case and a missing measurement, written first for the SpO2 case that fails today; clinician-app care plan specs; the Cypress goals API feature with a `>=` goal
- **Data:** the seed's "Maintain SpO2 above 95%" goal sets `>=`
- **Refs:** [FHIR R4 Goal.target.detail](https://hl7.org/fhir/R4/goal-definitions.html#Goal.target.detail_x_)
- **Tasks**
  - [ ] Comparator in DTOs and mapper (test first)
  - [ ] Progress rule
  - [ ] Care plan chip
  - [ ] Seed goal and docs

#### E10-S8 · Show one prior authorization status per order on the clinician dashboard
Labels: `payer` `frontend` · Size: M
- **AC**
  - [ ] An order with a tracked prior authorization shows one status chip (PA pended, PA overdue, Docs requested, Approved, Denied) where the CRD "PA needed" badge sits; the CRD cards stay available on the order
  - [ ] Under the order the dashboard shows "Decision due" or "Decision was due" with the time, the authorization number when approved, the denial reason when denied, and the payer name
  - [ ] "View request" opens a read-only dialog with the order's tracked request: status, authorization number, denial reason and decision due time, from the existing `GET /api/prior-auths`
  - [ ] When any of the patient's requests is overdue, a one-line critical banner under the patient header reads "Prior authorization decision overdue: <order>, due <time>" with a View order link that scrolls to the order
  - [ ] Open chart, + Note, Submit prior authorization, Complete documentation, Find in-network provider, the timeline and the trends keep working as today
- **Tests:** clinician-app specs for each chip, the dialog and the banner; the clinician prior authorization Cypress feature asserts the overdue chip and banner
- **Data:** the seeded overdue request for Priya Nair
- **Refs:** E9-S18
- **Tasks**
  - [ ] Status chip and line
  - [ ] View request dialog
  - [ ] Overdue banner
  - [ ] Specs, Cypress and screenshots

#### E10-S9 · Show each patient's last encounter on the clinician patient list
Labels: `backend` `frontend` · Size: S
- **AC**
  - [ ] `GET /api/patients` items gain `lastEncounterDate`, the latest `Encounter.period.start` date, found with one Encounter search for the page rather than one call per patient
  - [ ] The patient list's Last encounter column shows the date, or "—" when the patient has none, and sorts by it
- **Tests:** a `PatientService` test for patients with and without encounters and the single search; roster specs; the Cypress patients API and roster features
- **Data:** seeded encounters
- **Refs:** none
- **Tasks**
  - [ ] Field and search
  - [ ] Roster column
  - [ ] Tests and docs

#### E10-S10 · Add the clinician Schedule page
Labels: `backend` `frontend` · Size: L
- **AC**
  - [ ] `GET /api/appointments?from=&to=` (dates, optional `practitionerId`) lists appointments across patients sorted by start, each with patient name, MRN and the active coverage status; `?patientId=` keeps working
  - [ ] `POST /api/appointments/{id}/status` moves booked to arrived, arrived to fulfilled, and booked to noshow or cancelled, and answers 422 for any other change (`appointment:write`)
  - [ ] `/schedule` shows the week strip with a count per day, Mine and All clinicians pills, a "+ New appointment" dialog that uses the existing `POST /api/appointments`, and the day's table (time and length, patient link and MRN, reason, coverage chip, status chip, action)
  - [ ] The row action is Check in for booked, Start visit for arrived (marks it fulfilled and opens the chart) and Open chart otherwise
  - [ ] The Schedule nav link opens the page instead of the placeholder message, for every role with `appointment:read`
- **Tests:** clinic-api tests for the range search, coverage status and each status change, plus `AuthorizationMatrixTest` rows; clinician-app specs; Cypress appointments API and a schedule UI feature
- **Data:** the seed books one appointment today for each demo patient at fixed times and replaces it on a rerun
- **Refs:** [FHIR R4 Appointment status](https://hl7.org/fhir/R4/valueset-appointmentstatus.html)
- **Tasks**
  - [ ] Range search and status change
  - [ ] Schedule page and dialog
  - [ ] Seed visits for today
  - [ ] Tests, docs and screenshots

#### E10-S11 · Add the clinician Orders worklist
Labels: `payer` `backend` `frontend` · Size: L
- **AC**
  - [ ] `GET /api/orders/worklist?view=` (`needs-action`, `awaiting-payer`, `open`, `completed`) returns `{items, counts}` across patients from clinic data only (ServiceRequest with its CRD coverage, the linked QuestionnaireResponse and the stored prior authorization records), with no payer call (`clinical:read`)
  - [ ] Each item has the order, patient, date, priority, coverage, documentation status (not needed, not started, in progress with the answered count, complete), prior authorization status with due time and overdue flag, and the next step
  - [ ] `/orders` shows the view pills with counts and a table (Order with code, Patient, Ordered, Priority, Coverage, Documentation, Prior authorization, Next step)
  - [ ] Next step buttons open the existing dialogs: Continue documentation, Submit prior authorization and Attach documents; View opens the patient's dashboard
  - [ ] The Orders nav link opens the page instead of the placeholder message
- **Tests:** clinic-api tests for each view rule and status, plus `AuthorizationMatrixTest` rows; clinician-app specs; a Cypress orders feature
- **Data:** the seed adds open orders for Marcus Webb, Ramon Castillo and Robert Osei so every view has rows
- **Refs:** decision: the stored QuestionnaireResponse does not hold the question total and this page must not fetch a payer package per row, so documentation shows the answered count only
- **Tasks**
  - [ ] Worklist endpoint
  - [ ] Orders page
  - [ ] Seed orders
  - [ ] Tests, docs and screenshots

#### E10-S12 · Add the clinician Today page
Labels: `frontend` · Size: M
- **AC**
  - [ ] `/today` is the landing page after login and for `/`; the nav shows Today, Patients, Schedule, Orders and Inbox
  - [ ] The header shows the date and "N visits · N items need you"
  - [ ] The Schedule card lists today's visits from the E10-S10 endpoint with Seen and Next markers and a Full day link
  - [ ] Needs your attention lists active alerts (High BP, Decision overdue, Document request, Prior authorization) and the needs-action orders from E10-S11, each with its action (Acknowledge, View order, Attach documents, Continue)
  - [ ] The Next patient card shows the next booked or arrived visit: name, age, sex and plan, the latest blood pressure, the last encounter note and any pending prior authorization, with Open dashboard
  - [ ] Front desk users see the Schedule card only
- **Tests:** clinician-app specs for each card and the front desk view; a Cypress today feature
- **Data:** the E10-S10 visits for today
- **Refs:** depends on E10-S10 and E10-S11
- **Tasks**
  - [ ] Route and landing
  - [ ] Cards
  - [ ] Specs, Cypress and screenshots

#### E10-S13 · Fix the patient home status, oxygen threshold and heart rate card
Labels: `backend` `frontend` · Size: M
- **AC**
  - [ ] Home lists the patient's pending prior authorizations under the status ("1 thing in progress") with the service name and "Waiting for insurer approval", linking to My insurance; with nothing pending it reads as today
  - [ ] Oxygen uses one threshold everywhere, the API's `spo2.ref.min` (95): the home status, the vitals band, the legend "Below 95%", the explanation text and the record-vitals warning
  - [ ] The vitals subtitle names the selected period ("Last 7 days", "Last 30 days", "Last 90 days")
  - [ ] `GET /api/patients/{id}/trends` accepts `hr` (LOINC 8867-4, `/min`), and the vitals page shows a Heart rate card with the latest value, "Resting, usually 60 to 100" and a line chart
  - [ ] Blood pressure, oxygen and weight cards, the period selector and the four record-vitals steps keep working as today
- **Tests:** a `TrendsService` test for `hr`; patient-app specs for the home list, the threshold and the heart rate card; the patient-app Cypress record-vitals feature with 94% oxygen
- **Data:** seeded heart rate readings
- **Refs:** `clinical.thresholds.spo2-warn`
- **Tasks**
  - [ ] Pending list on home
  - [ ] One oxygen threshold
  - [ ] Heart rate trend and card
  - [ ] Specs, Cypress and screenshots

#### E10-S14 · Restyle the patient's My insurance and fix the profile
Labels: `payer` `frontend` · Size: S
- **AC**
  - [ ] My insurance uses the home card style: a coverage card (plan with an Active pill, payer, member ID, start, end or "Ongoing"), a prior authorization card per request (service name or "Prior authorization", status chip, status sentence, updated date, mono reference) and the claims cards
  - [ ] The profile keeps one working Sign out row and drops the "Sign out · Coming soon" row
- **Tests:** patient-app specs for the insurance cards and the profile; the patient-app Cypress insurance feature
- **Data:** none
- **Refs:** none
- **Tasks**
  - [ ] Insurance cards
  - [ ] Profile row
  - [ ] Specs, Cypress and screenshots

#### E10-S15 · Restore Tony Stark's pended prior authorization when the seed reruns after a decision
Labels: `payer` `bug` · Size: S
- **AC**
  - [ ] When the seed finds Tony Stark's cardiac stress test Claim already decided, it deletes the Claim, its ClaimResponse and the PDex prior authorization ExplanationOfBenefit, then submits the PAS fixture again so the request is pended
  - [ ] An undecided request is left as it is
  - [ ] Two seed runs in a row pass with the same counts, also after the request was decided in the payer app
- **Tests:** seed-demo-data unit tests for discarding a decided prior authorization and for a ClaimResponse without its Claim; two seed runs, and a third after deciding the request
- **Data:** none
- **Refs:** [PAS ClaimResponse review action](https://hl7.org/fhir/us/davinci-pas/STU2/StructureDefinition-profile-claimresponse.html); same cleanup as E10-S6, which replaces Priya Nair's request
- **Tasks**
  - [ ] Replace a decided request
  - [ ] Unit tests
  - [ ] Seed twice and again after a decision


## 8. GitHub tracking

Each epic is a GitHub issue labelled `epic`, with its stories attached as sub-issues. Milestones M0–M10 match the epics. Issues copy the story text at creation time; if they drift, this file wins.

| Epic | Issue | Stories (sub-issues) |
|---|---|---|
| E0 | #56 | S1 #57, S2 #58, S3 #59, S4 #60, S5 #61, S6 #62, S7 #63, S8 #64, S9 #65 |
| E1 | #66 | S1 #67, S2 #68, S3 #69 |
| E2 | #70 | S1 #71, S2 #72, S3 #73, S4 #74 |
| E3 | #75 | S1 #76, S2 #77, S3 #78, S4 #79, S5 #80 |
| E4 | #81 | S1 #82, S2 #83, S3 #84, S4 #85, S5 #86, S6 #87, S7 #88, S8 #89 |
| E5 | #90 | S1 #91, S2 #92, S3 #93 |
| E6 | #94 | S1 #95, S2 #96, S3 #97, S4 #98, S5 #99, S6 #100 |
| E7 | #101 | S1 #102, S2 #103, S3 #104, S4 #105 |
| E8 | #106 | S1 #107, S2 #108, S3 #109, S4 #110, S5 #111 |
| E9 | #195 | S1 #159, S2 #153, S3 #142, S4 #182, S5 #180, S6 #181, S7 #179, S8 #187, S9 #185, S10 #186, S11 #183, S12 #184, S13 #210, S14 #211, S15 #212, S16 #201, S17 #207, S18 #208, S19 #247, S20 #242, S21 #249, S22 #253, S23 #254, S24 #256, S25 #262, S26 #286, S27 #300, S28 #301, S29 #306, S30 #308, S31 #305 |
| E10 | #214 | S1 #215, S2 #216, S3 #217, S4 #218, S5 #219, S6 #220, S7 #221, S8 #222, S9 #223, S10 #224, S11 #225, S12 #226, S13 #227, S14 #228, S15 #238 |
