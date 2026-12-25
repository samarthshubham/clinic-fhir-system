# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

# clinic-fhir-system — Claude Context

A portfolio/learning project: a FHIR-compliant clinic management system built with Java 25, Spring Boot, HAPI FHIR, and Angular 21.

**Prototype scope.** No real users will use this system. Build it to industry standards, but only these block a merge or are logged as issues:
- Conformance to every Da Vinci IG on the roadmap (CRD, DTR, PAS, HRex, CDex, PDex, Plan-Net, Formulary) and FHIR R4 / US Core: wrong profiles, hooks, card or prefetch shapes, SDC/DTR semantics, fixtures that fail ig-validate, suppressed validator rules.
- Security and privacy: PHI sent to the wrong party, auth or scope bypass, injection or SSRF, committed secrets.
- Correctness of the core flow: wrong coverage, PA or decision data, data loss, a crash on valid IG input, a seed that is not idempotent.
- Broken project rules and gates: ArchUnit/ADR layering, tests, coverage, CI.

Anything else (UX polish and double-submit, rare multi-record edge cases outside the demo scenarios, performance, optional doc wording, tests beyond the AC) gets one review reply, `Deferred (prototype scope): <reason>`, and no issue. When the work belongs to a later roadmap story, add a one-line comment on that story's issue linking the PR comment. This never allows lowering gates, skipping tests or editing AC. Exception: a placeholder or missing UI entry point for a backend feature that is already built (e.g. a header button for a merged flow) is in scope. Log an issue and wire it, so the delivered work can be demonstrated.

---

## Architecture

```
Angular (care-platform/)
    ↓ REST JSON  (proxy → localhost:9090)
clinic-api  (Spring Boot 3.5 / Java 25, port 9090)
    ↓ FHIR REST HTTP
HAPI FHIR JPA Server v7.4.0  (port 8080; the payer HAPI on :8081 runs v9.0.0)
    ↓ JPA
PostgreSQL 15  (owned entirely by HAPI — Spring Boot never queries it directly)
```

**Spring Boot is not a pass-through proxy.** It owns all business logic, DTO validation, and DTO↔FHIR mapping. FHIR types never reach the HTTP client: every endpoint returns plain JSON DTOs.

---

## Repository Layout

```
clinic-api/         Spring Boot backend (Maven)
  src/main/java/io/github/samarthshubham/clinic/
    client/         CrdClient (payer-api CRD order-sign / appointment-book, 2 s timeout, fails open),
                    PayerTokenClient (client_credentials system token, cached until expiry), CrdResult,
                    DtrClient + DtrPackage (payer-api `$questionnaire-package`; failures are PayerApiException → 503)
    config/         FhirConfig, ClinicalThresholds, SecurityConfig, JwtConfig, AuthProperties,
                    PayerApiConfig + PayerApiProperties (clinic.payer.*)
    security/       Role, Permission, RolePermissions, PatientAccess, JsonSecurityErrorHandler
    controller/     PatientController, EncounterController, VitalsController,
                    PractitionerController, ConditionController, MedicationController,
                    AppointmentController, ServiceRequestController, DocumentationController,
                    DiagnosticReportController, CarePlanController, GoalController,
                    CoverageController, DashboardController, AlertController, MessageController, AuthController
    service/        PatientService, EncounterService, VitalsService,
                    PractitionerService, ConditionService, MedicationService,
                    AppointmentService, ServiceRequestService, DiagnosticReportService,
                    CarePlanService, GoalService, CoverageService, CrdService,
                    SnapshotService, TrendsService, TimelineService,
                    DashboardService, ConditionEvaluationService,
                    HighBpAlertService, Notifier, LoggingSmsNotifier, FlagNotifier, AlertService,
                    MessageService (patient and care team messages as FHIR Communication),
                    AuthService, TokenService, StaffAccountBootstrap
    service/dtr/    DtrPrepopulationService (prefills a DTR Questionnaire from the provider chart into a
                    QuestionnaireResponse, `information-origin` = auto-client; evaluates calculated, enableWhen,
                    candidate and context expressions and `itemPopulationContext` into a DtrFormState), DtrExpressionEvaluator
                    (FHIRPath `initialExpression` / `variable` and `x-fhir-query` via the HL7 FHIRPathEngine),
                    DtrCqlEvaluator (`text/cql` / `text/cql-identifier` statements from the package CQL Libraries via `cqf-fhir-cr`;
                    a statement reads only declared types the form's `x-fhir-query` variables fetched, and the answers so far as the Library's QuestionnaireResponse parameter),
                    DtrService (order documentation: QuestionnaireResponse in the provider HAPI, linked to the
                    order with `qr-context`; enableWhen, required items, information-origin per answer, signature,
                    lookupQuestionnaire candidates, ValueSets from the payer's preferred terminology server)
    mapper/         PatientMapper, EncounterMapper, ObservationMapper,
                    PractitionerMapper, ConditionMapper, MedicationMapper,
                    AppointmentMapper, ServiceRequestMapper, DiagnosticReportMapper,
                    CarePlanMapper, GoalMapper, CoverageMapper, FlagMapper, CommunicationMapper, DocumentationMapper (DTR form),
                    PageMapper (search result → PageResponse), FhirValues,
                    UsCoreProfiles (US Core 7.0.0 meta.profile URLs)
    dto/            PatientRequest, EncounterRequest, VitalsRequest,
                    PractitionerRequest, ConditionRequest, MedicationRequest,
                    AppointmentRequest, ServiceRequestRequest, DiagnosticReportRequest,
                    CarePlanRequest, GoalRequest, CoverageRequest,
                    PatientResponse, EncounterResponse, ObservationResponse,
                    PractitionerResponse, ConditionResponse, MedicationResponse,
                    AppointmentResponse, ServiceRequestResponse, DiagnosticReportResponse,
                    CarePlanResponse, GoalResponse, CoverageResponse, PageResponse<T>,
                    SnapshotResponse, TrendsResponse, TimelineEvent, DashboardResponse,
                    AlertItem, VitalReading, LatestVitals, GoalProgress,
                    DataPoint, BpSeries, SimpleSeries, ClinicianAlert, AlertResponse,
                    GroupedObservation, PatientSummary, DocumentationRequest, DocumentationItemAnswers,
                    DocumentationResponse, DocumentationItem, DocumentationAnswer, DocumentationValue,
                    DocumentationCoding, DocumentationEnableWhen, DocumentationOption, DocumentationContext,
                    DocumentationQuantity, DocumentationReference, DocumentationAttachment, NewThreadRequest, ReplyRequest,
                    MessageResponse, MessageThreadSummary, MessageThreadResponse, UnreadCountResponse, MessageActor,
                    LoginRequest, RefreshRequest, TokenResponse, AuthUser  (all Java records)
    exception/      ResourceNotFoundException, ReferenceValidationException,
                    UnauthorizedWebhookException, DocumentationNotFoundException (404),
                    DocumentationValidationException (422), DocumentationConflictException (409),
                    GlobalExceptionHandler, ErrorResponse
  seed-data/        13 Synthea FHIR R4 patient bundles + load.sh
  integration-tests/ Postman collections (one per resource)

payer-api/          Payer Spring Boot service (Maven, port 9095), client of the payer HAPI :8081
  src/main/java/io/github/samarthshubham/payer/
    interop/        PayerFhirServer (HAPI RestfulServer at /fhir), ImplementationGuideCapabilityInterceptor,
                    QuestionnairePackageProvider (DTR Questionnaire/$questionnaire-package with CRD assertion context ids, $next-question for adaptive forms, $log-questionnaire-errors; system tokens only),
                    ValueSetExpandProvider (ValueSet/$expand, system/Questionnaire.r, system tokens only),
                    ClaimSubmitProvider (PAS Claim/$submit, system/Claim.c, system tokens only; docs/11 §3 "PAS"),
                    PasSubscriptionProvider (PAS topic-based Subscription CRUD for registered clients, system/Subscription.crud; notifications on approve or deny; docs/11 §3 "PAS subscriptions"),
                    ProviderAccessProvider (PDex/ATR Group and asynchronous HAPI bulk export, registered provider clients),
                    PayerToPayerProvider (HRex Patient/$member-match with consent, consented Patient/$export; registered partner payers),
                    ScopeInterceptor (SMART scopes + member compartment); auth per docs/15-payer-auth.md
    cdshooks/       CRD over CDS Hooks: GET /cds-services (public), POST /cds-services/{order-sign,order-select,appointment-book,encounter-start,order-dispatch}-crd
                    (system/Coverage.r token, or a trusted CDS client JWT via CdsClientAuthentication and payer.crd.trusted-clients); CrdHookService, CoverageDecisions, PrefetchResolver (docs/11-payer-architecture.md §3)
    config/         FhirConfig, RestfulServerConfig, ImplementationGuideProperties (IGs listed in /fhir/metadata),
                    CrdProperties (payer.crd: payer identifiers, prefetch fallback allow-list), ClockConfig
    controller/     AuthController, OAuthTokenController, MemberController (/api/members, docs/11-payer-architecture.md §3)
    service/ mapper/ MemberService + MemberMapper (payer HAPI Patient, Coverage, InsurancePlan, preauthorization Claims),
                    CoverageRuleService (coverage-rules.yaml), MemberCoverageService, AuditEventService,
                    ClaimSubmitService + PasRequest + PriorAuthAdjudicator + SlaClock (PAS: validate, adjudicate, store, deadline)
    security/ dto/ exception/   same layout as clinic-api
  openapi.yaml      Payer staff JSON, CDS Hooks and FHIR API reference
  integration-tests/ Postman collections for the seeded payer stack

care-platform/      Angular 21 Nx monorepo
  apps/clinician-app/   Clinician-facing UI: login, Today, patient roster, schedule, orders worklist, 3-panel dashboard, Inbox
  apps/patient-app/     Patient-facing UI: login, home, vitals (charts + recording), messages, profile
  apps/payer-app/       Payer UM reviewer UI: login, top bar shell (Queue, Members search + /members/:id detail, Directory, Metrics); proxies /api → payer-api :9095
  apps/clinician-app-e2e/, apps/patient-app-e2e/, apps/payer-app-e2e/  Cypress + Cucumber e2e suites (@api, @ui, @journey)
  apps/seed-demo-data/  Cucumber-driven idempotent seed data (8 patient profiles)
    src/features/       patients.feature, marcus-webb.feature, priya-nair.feature, gerald-horton.feature,
                        sandra-okafor.feature, ramon-castillo.feature, aisha-chen.feature,
                        robert-osei.feature, tony-stark.feature, staff-practitioners.feature (user-admin, user-clinician, user-frontdesk),
                        payer/payer-plans.feature, payer/payer-partners.feature, payer/payer-members.feature,
                        payer/payer-terminology.feature, payer/payer-questionnaires.feature (payer HAPI :8081)
                        messaging/messaging.feature (three patient and care team conversations, provider HAPI)
    src/step-definitions/  background.steps.ts, patient.steps.ts, encounter.steps.ts,
                           vitals.steps.ts, clinical.steps.ts, coverage.steps.ts, payer.steps.ts
    src/support/        api-client.ts, world.ts, date-helpers.ts
  libs/auth/            @care-platform/auth: shared login, token interceptor, guards (provideAuth per app), skip link
  libs/e2e-support/     Shared Cucumber steps and cleanup tasks for the e2e suites (provider HAPI, and payer HAPI with sweepBeforeRun({ payer: true }))

fixtures/davinci/       Golden Da Vinci fixtures per IG (provider, crd, dtr, pas, cdex, pdex, plan-net, formulary); test resources in both
                        Maven modules, validated by the ig-validate CI job (.github/scripts/ig-validate.sh); provenance in its README;
                        provider/ = clinic-api US Core mapper output

terminology/            Terminology for payer HAPI validation
  valuesets/            DTR ValueSets (valueset-*.json); pas/ holds limited demo expansions for PAS X12 bindings, sourced from published PAS examples
  questionnaires/       DTR Questionnaires for the four documentation orders, plus the adaptive home-oxygen form and its question set
  libraries/            CQL Libraries for those Questionnaires
  codesystems/          CPT, HCPCS, ICD-10-CM and X12 demo fragments, plus complete THO and DTR snapshots;
                        payer-terminology.feature populates the native index and PUTs every ValueSet, Library and Questionnaire by id; ig-validate checks the source files, and both Maven modules copy valuesets, questionnaires and libraries to the test classpath for the golden tests. The Formulary seed expands the IG’s RxNorm term-type ValueSets against the payer HAPI’s persistent Lucene index

infra/
  docker-compose.yml    HAPI FHIR 7.4.0 (rest-hook subscriptions on) + payer HAPI 9.0.0 :8081 (Da Vinci IGs) + PostgreSQL 15 + Prometheus + Grafana
  postgres/             create-payer-db.sh: creates the hapi_payer database (one-shot postgres-init service)
  payer/                smoke.sh (payer IG smoke test) + HealthCheck.java (healthcheck for both distroless HAPI images)
  prometheus/           Scrape config for clinic-api and payer-api /actuator/prometheus
  grafana/              Provisioned clinic-api dashboard + 5xx alert

docs/
  00-architecture.md    System design
  01-module-design.md   Package structure + layer rules
  02-api-design.md      Full REST API reference with request/response shapes
  03-fhir-mapping.md    DTO→FHIR field mappings + LOINC codes
  04-key-flows.md       Sequence diagrams
  05-database.md        PostgreSQL internals (HAPI-owned)
  06-mvp-plan.md        MVP checklist
  07-best-practices.md  Spring + FHIR patterns
  08-design-system.md   Angular Material M3 design system spec
  09-bp-alerts-demo.md  High BP subscription alerts + scripted demo
  10-auth.md            JWT authentication + role → permission RBAC
  11-payer-architecture.md  Payer service and FHIR boundaries
  12-prior-auth-crd-dtr-pas.md  Prior authorization and CDex walkthrough
  13-payer-data-exchange-pdex.md  Patient Access, Provider Access and clinic import
  14-directory-formulary.md  Public Plan-Net and Drug Formulary catalogs
  15-payer-auth.md      payer-api staff login, /oauth/token client_credentials, SMART scope enforcement
  16-payer-test-strategy.md Test levels and test data for the payer work
  roadmap/payer-davinci.md  Payer + Da Vinci roadmap: goal, NFRs, backlog with AC
  adr/                  Architecture decision records (payer work)
  diagrams/             Mermaid sources + rendered PNGs
  openapi.yaml          Clinic OpenAPI reference served by Swagger UI (./swagger.sh, dev.sh)
```

---

## Serena (semantic code tools)

Use Serena tools when they are available in the session; otherwise use the standard Read/Grep/Glob/Edit tools. Serena is not required.

| Task | Serena tool | Do NOT use |
|---|---|---|
| Find a class or method | `find_symbol` | Grep |
| Understand a file's structure | `get_symbols_overview` | Read (whole file) |
| Replace a method/class body | `replace_symbol_body` | Edit / Write |
| Find callers of a function | `find_referencing_symbols` | Grep |
| Add code to end/start of file | `insert_after_symbol` / `insert_before_symbol` | Write |

When Serena is available, call `mcp__serena__initial_instructions` then `mcp__serena__check_onboarding_performed` before starting a code task. Its project memories are `code_style`, `project_overview`, `suggested_commands`, `tech_stack`.

---

## Development Commands

### Infrastructure (run from project root)
```bash
./dev.sh                                            # whole stack: Docker, clinic-api, payer-api, the 3 apps, Swagger; waits for the payer HAPI
docker compose -f infra/docker-compose.yml up -d    # start HAPI FHIR + Postgres (payer HAPI on 8081 too)
bash infra/payer/smoke.sh                           # check the payer HAPI loaded the Da Vinci IGs
docker compose -f infra/docker-compose.yml down     # stop (keep data)
docker compose -f infra/docker-compose.yml down -v  # stop + wipe data
```

### clinic-api (run from clinic-api/)
```bash
./mvnw spring-boot:run
./mvnw clean package
./mvnw test
./mvnw verify          # tests + JaCoCo report at target/site/jacoco/index.html; fails below 90% line coverage
./mvnw spotless:apply   # format Java (Google style)
./mvnw spotless:check
```

### payer-api (run from payer-api/)

`dev.sh` starts payer-api on 9095 and payer-app on 4400. The Swagger UI
selector on 8082 serves both API references. Seed the stack before exercising
payer workflows. Use the app's dev reviewer or payer administrator login
for the queue, members, directory and metrics. FHIR and CRD clients use the
separate payer OAuth flow. [Payer authentication](docs/15-payer-auth.md)
```bash
./mvnw spring-boot:run  # http://localhost:9095/fhir/metadata
./mvnw verify           # tests + JaCoCo; fails below 90% line coverage
./mvnw spotless:apply
```

### care-platform (run from care-platform/)
```bash
npx nx serve clinician-app    # dev server — proxies /api → localhost:9090
npx nx serve patient-app
npx nx serve payer-app        # port 4400 — proxies /api → localhost:9095 (payer-api)
npx nx test payer-app --coverage --watch=false
npx nx build clinician-app
npx nx test clinician-app
npx nx test clinician-app --coverage --watch=false   # lcov + report in coverage/clinician-app/
npx nx test seed-demo-data --coverage
npx nx test auth --coverage --watch=false
npx nx test e2e-support --coverage
NX_DAEMON=false npx nx run-many -t e2e -p clinician-app-e2e patient-app-e2e --parallel=1   # needs the stack running
NX_DAEMON=false npx nx e2e payer-app-e2e   # needs payer-api (dev profile) and both HAPI servers for cleanup
```

### Inferno conformance

Follow the [Inferno runbook](infra/inferno/README.md) to test the payer with a dedicated synthetic stack.

### IG validation (run from project root)
```bash
bash .github/scripts/ig-validate.sh   # golden fixtures + target/fhir-out of both APIs; pinned validator_cli.jar, tx.fhir.org
```

### Seed data
```bash
bash clinic-api/seed-data/load.sh           # loads 13 Synthea patients into HAPI FHIR
npx nx run seed-demo-data:seed              # idempotent Cucumber seed — 8 realistic patients; needs clinic-api, payer-api and both HAPI servers
```

---

## Commits

This is a personal project. Keep commits lightweight.

**Default to subject-only commits, imperative mood, with Conventional Commits prefix:**
- `feat: add dark mode toggle`
- `fix: off-by-one in pagination`
- `refactor: auth into hook`
- `chore: bump deps`
- `wip: trying new layout`

**Rules:**
- Commit when something works, or before trying something risky. Frequency over perfection.
- Never commit secrets (`.env`, API keys, tokens). Check `.gitignore` first.
- Never commit `node_modules/`, build output, `.DS_Store`, or other generated files.
- Add a one-line body only if I'd forget *why* in a week. Otherwise skip it.
- `wip:` prefix is fine for checkpoints.

**PR review:** the `claude-review` check runs the `incremental-review` skill (`.claude/skills/incremental-review/SKILL.md`) on every push, on Opus. Each run posts its own summary comment, so earlier findings stay visible, plus an inline comment for each line-level finding. `.github/scripts/review-state.sh` reads the last reviewed commit from the newest summary, so only new non-merge commits are reviewed. Run it locally with `/incremental-review <pr-number>`.

**CI scope:** `ci.yml` skips test jobs for areas a PR doesn't touch (`.github/scripts/changed-areas.sh`). `e2e.yml` runs only the Cypress suites a PR can break (`.github/scripts/e2e-suites.sh`; docs, unit tests and the seed don't count), and runs every suite on pushes to main.

**Payer roadmap:** payer and Da Vinci work follows `docs/roadmap/payer-davinci.md`, one story per PR, named in the PR template's `Roadmap story:` line. The `roadmap-review` check runs `.github/scripts/roadmap-guard.sh` and then the `roadmap-review` skill, which scores the PR against its story's AC, required tests and data, the ADRs in `docs/adr/` and the end-to-end goal. It fails unless the verdict is Aligned. Run it locally with `/roadmap-review <pr-number>`. If scope changes, update the roadmap in the same PR.

**Roadmap issues:** each story has an issue (roadmap §8) under its epic. The PR says `Closes #n` (story finished) or `Part of #n` (partial), and the issue's AC and task boxes are ticked for what the PR delivers. The `issue-sync` check (`.github/scripts/issue-sync-check.py`) fails when the issue isn't referenced, is closed, is under the wrong epic or milestone, has AC that differ from the roadmap, or has unticked boxes on a closing PR; editing the issue re-runs it (`issue-sync-rerun.yml`). `epic-progress.yml` closes an epic when its last story closes and reopens it when a story reopens. Never close an epic from a PR.

**Slow down and confirm with me before:**
- Force-pushing or rewriting history.
- Destructive changes (migrations, deletions, `rm -rf` in scripts) — commit current state first as a safety net.
- Committing if you spot a secret already in the repo — flag it so I can rotate it.

**Don't add:**
- Co-author trailers or AI attribution.
- Long commit bodies explaining obvious diffs.
- Issue/ticket references.
- Any mention of gitignored files or changes — ignore them completely, don't stage or reference them.

---

## Backend Conventions (Java / Spring Boot)

- **DTOs** are Java `record` types. Use `@NotBlank`, `@NotNull` from `jakarta.validation`. Annotate controller params with `@Valid`.
- **Controllers** do HTTP routing only — `@RestController`, `@RequestMapping`, `ResponseEntity<T>`. No business logic.
- **Services** hold business logic. Constructor injection only (no `@Autowired` on fields). Inject `IGenericClient` + mapper.
- **Mappers** are `@Component` classes with `toFhir(request)` and `toResponse(resource)`. FHIR types (`org.hl7.fhir.r4.model.*`) are confined here and in services — **never in controllers or DTOs** (enforced by `ArchitectureTest`, ArchUnit).
- **Services** return response DTOs to controllers. When another service needs the FHIR resource, expose a separate method (e.g. `PatientService.findPatient` → `Patient`, `getPatient` → `PatientResponse`).
- **Config** uses `@Configuration` + `@Bean`. `IGenericClient` is thread-safe; one shared bean.
- **Error response shape**: `{ "status": int, "message": String }` — plain JSON, not FHIR.
- **`ResourceNotFoundException(resourceType, id)`** — throw when HAPI returns 404.
- **Logging**: `@Slf4j` (Lombok). Avoid `@Data` on mutable entities.
- **Formatting**: Google Java Format via Spotless. Run `./mvnw spotless:apply` before committing. Enforced by Husky pre-commit hook.
- **No comments** unless the WHY is non-obvious.

### Response format
All endpoints return plain JSON (`Content-Type: application/json`) via Spring's default Jackson converter. No FHIR resource is ever serialized to the client.
- **CRUD endpoints** return flat response records: `id`, the matching `*Request` fields, and a few read-only extras (e.g. `PatientResponse.active`). References are flattened to ids (`patientId`, `encounterId`, …). Missing fields are `null`. Dates come from the stored FHIR value, not the server's time zone.
  - `POST`, `GET /{id}` → single `XResponse`
  - `GET ?query` → `PageResponse<XResponse>` `{ "items": [...], "total": n }` (`items` = first page of HAPI results, `total` = HAPI's total; no paging yet)
  - `POST /api/vitals` → `ObservationResponse[]` (one per recorded vital)
- **Experience API endpoints** (`/snapshot`, `/trends`, `/timeline`, `/dashboard`) return aggregated DTOs.

---

## FHIR Mapping Rules

All resources use **FHIR R4**. FHIR server: `http://localhost:8080/fhir` (configured in `application.yaml` as `fhir.server.url`).

Mappers set the **US Core 7.0.0** `meta.profile` on Patient, Practitioner, Encounter, Condition (`us-core-condition-problems-health-concerns`), ServiceRequest, Coverage and the payer Organization (`UsCoreProfiles`), and fill what the profile requires. Mapper tests compare their output with the golden files in `fixtures/davinci/provider/` (see `docs/03-fhir-mapping.md`). Date-only fields are stored at day precision.

### Patient
| Request field | FHIR path |
|---|---|
| `firstName` + `lastName` | `Patient.name[0]` (HumanName) |
| `dateOfBirth` | `Patient.birthDate` |
| `gender` | `Patient.gender` (AdministrativeGender enum) |
| `phone` | `Patient.telecom[system=phone]` |
| `email` | `Patient.telecom[system=email]` |
| `mrn` *(optional; generated `PX-########` when missing)* | `Patient.identifier[system=http://praxis.clinic/fhir/identifier/mrn]` (type `v2-0203#MR`) |

### Encounter
| Request field | FHIR path |
|---|---|
| `patientId` | `Encounter.subject` → `Patient/{id}` |
| `visitDate` | `Encounter.period.start` |
| `reason` | `Encounter.reasonCode[0].text` |
| `status` | `Encounter.status` |

### Vitals — each vital is a **separate Observation** (FHIR standard)
| Vital | LOINC code | Unit |
|---|---|---|
| Systolic BP | `8480-6` | `mm[Hg]` |
| Diastolic BP | `8462-4` | `mm[Hg]` |
| Weight | `29463-7` | `kg` |
| SpO2 | `59408-5` | `%` |
| Heart rate | `8867-4` | `/min` |
| Temperature | `8310-5` | `Cel` |

LOINC system URI: `http://loinc.org`. Units system: `http://unitsofmeasure.org`. Status always `final`.

### Encounter (updated)
| Request field | FHIR path |
|---|---|
| `patientId` | `Encounter.subject` → `Patient/{id}` |
| `visitDate` | `Encounter.period.start` |
| `reason` | `Encounter.reasonCode[0].text` |
| `status` | `Encounter.status` |
| `practitionerId` *(optional)* | `Encounter.participant[type=ATND].individual` → `Practitioner/{id}` |
| `note` *(optional)* | `Encounter.extension[url=http://praxis.clinic/fhir/extension/encounter-note].valueString` |
| *(fixed)* | `Encounter.class` = `v3-ActCode#AMB`, `Encounter.type[0]` = SNOMED `308335008` |

### Condition
| Request field | FHIR path |
|---|---|
| `patientId` | `Condition.subject` |
| `encounterId` *(optional)* | `Condition.encounter` |
| `code` | `Condition.code.coding[0].code` |
| `display` | `Condition.code.text` |
| `clinicalStatus` | `Condition.clinicalStatus` (system: `http://terminology.hl7.org/CodeSystem/condition-clinical`) |
| `onsetDate` | `Condition.onsetDateTime` |
| *(fixed)* | `Condition.category[0]` = `condition-category#problem-list-item` |

### MedicationStatement
| Request field | FHIR path |
|---|---|
| `patientId` | `MedicationStatement.subject` |
| `medicationName` | `MedicationStatement.medication[CodeableConcept].text` |
| `status` | `MedicationStatement.status` |
| `dosageText` | `MedicationStatement.dosage[0].text` |
| `startDate` | `MedicationStatement.effective[Period].start` |

### Appointment
| Request field | FHIR path |
|---|---|
| `patientId` | `Appointment.participant[actor=Patient]` |
| `practitionerId` *(optional)* | `Appointment.participant[actor=Practitioner]` |
| `start` / `end` | `Appointment.start` / `Appointment.end` |
| `description` | `Appointment.description` |
| `status` | `Appointment.status` |

### ServiceRequest
| Request field | FHIR path |
|---|---|
| `patientId` | `ServiceRequest.subject` |
| `encounterId` *(optional)* | `ServiceRequest.encounter` |
| `practitionerId` *(optional)* | `ServiceRequest.requester` |
| `display` | `ServiceRequest.code.text` |
| `codeSystem` + `code` *(optional, both or neither)* | `ServiceRequest.code.coding[0].system` / `.code` |
| `category` | `ServiceRequest.category[0].text` |
| `status` | `ServiceRequest.status` (`active` → `completed` when DiagnosticReport is created) |
| `priority` | `ServiceRequest.priority` |
| `authoredOn` | `ServiceRequest.authoredOn` |
| *(fixed)* | `ServiceRequest.intent` = `order` |
| *(CRD)* | `coverage-information` extension from `order-sign` + `http://praxis.clinic/fhir/extension/crd-card` per card → response `coverage`, `cards[]` |

### DiagnosticReport
| Request field | FHIR path |
|---|---|
| `patientId` | `DiagnosticReport.subject` |
| `encounterId` *(optional)* | `DiagnosticReport.encounter` |
| `serviceRequestId` *(optional)* | `DiagnosticReport.basedOn[0]` — also auto-marks ServiceRequest `completed` |
| `title` | `DiagnosticReport.code.text` |
| `status` | `DiagnosticReport.status` |
| `issued` | `DiagnosticReport.issued` |
| `conclusion` | `DiagnosticReport.conclusion` |
| `resultIds[]` | `DiagnosticReport.result[]` → Observation references |

### CarePlan
| Request field | FHIR path |
|---|---|
| `patientId` | `CarePlan.subject` |
| `conditionIds[]` | `CarePlan.addresses[]` → Condition references |
| `title` | `CarePlan.title` |
| `status` | `CarePlan.status` |
| `periodStart` | `CarePlan.period.start` |
| `goalIds[]` | `CarePlan.goal[]` → Goal references |

### Goal
| Request field | FHIR path |
|---|---|
| `patientId` | `Goal.subject` |
| `description` | `Goal.description.text` |
| `status` | `Goal.lifecycleStatus` |
| `targetMeasureCode` | `Goal.target[0].measure.coding[0].code` (LOINC) |
| `targetMeasureDisplay` *(optional)* | `Goal.target[0].measure.coding[0].display` |
| `targetValue` | `Goal.target[0].detail[Quantity]` |
| `targetUnit` *(optional)* | `Goal.target[0].detail[Quantity].unit` / `.code` (UCUM) |
| `targetComparator` *(optional: `<`, `<=`, `>=`, `>`; unset = at or below the target)* | `Goal.target[0].detail[Quantity].comparator` |
| `targetDate` | `Goal.target[0].due[DateType]` |

### Practitioner
| Request field | FHIR path |
|---|---|
| `firstName` + `lastName` | `Practitioner.name[0]` (HumanName) |
| `specialty` | `Practitioner.qualification[0].code.text` |
| `npi` *(optional)* | `Practitioner.identifier[system=NPI]` |
| `email` *(optional)* | `Practitioner.telecom[system=email]` |

### Coverage
| Request field | FHIR path |
|---|---|
| `patientId` | `Coverage.beneficiary` |
| `memberId` | `Coverage.identifier[system=http://praxishealthplan.example/fhir/identifier/member-id]` (type `v2-0203#MB`) + `Coverage.subscriberId` |
| `status` | `Coverage.status` |
| `relationship` *(optional, default `self`)* | `Coverage.relationship` (subscriber-relationship) |
| `periodStart` / `periodEnd` *(optional)* | `Coverage.period.start` / `.end` |
| `planName` *(optional)* | `Coverage.class[type=plan]` |
| `payerId` + `payerName` | `Coverage.payor[0]` → payer `Organization` found by `identifier=http://praxis.clinic/fhir/identifier/payer|{payerId}`, created when missing |

### Alert thresholds (`ClinicalThresholds` config, `application.yaml`)
| Property | Default | Meaning |
|---|---|---|
| `clinical.thresholds.systolic-warn` | `140` | Systolic BP warning level |
| `clinical.thresholds.systolic-critical` | `180` | Systolic BP critical level |
| `clinical.thresholds.diastolic-warn` | `90` | Diastolic BP warning level |
| `clinical.thresholds.diastolic-critical` | `120` | Diastolic BP critical level |
| `clinical.thresholds.spo2-warn` | `95.0` | SpO2 warning level (below) |
| `clinical.thresholds.spo2-critical` | `90.0` | SpO2 critical level (below) |
| `clinic.default-org-id` | `seed-default-org` | HAPI FHIR Organization ID for care team |
| `clinic.alerts.webhook-url` | `http://host.docker.internal:9090/api/alerts/bp-subscription` | Rest-hook endpoint HAPI calls for critical systolic BP |
| `clinic.alerts.webhook-secret` | `${CLINIC_ALERTS_WEBHOOK_SECRET:}`; dev profile default `dev-only-alert-secret` | Shared secret HAPI sends as `X-Alert-Secret`; webhook returns 401 otherwise; startup fails when empty |
| `clinic.alerts.first-lookback` | `24h` | How far back the first notification after a restart searches (may re-alert) |
| `clinic.payer.base-url` | `${CLINIC_PAYER_API_URL:http://localhost:9095}` | payer-api base URL for CRD hooks and `/oauth/token` |
| `clinic.payer.client-id` / `scope` | `clinic-api` / `system/Claim.c system/Claim.r system/Coverage.r system/Questionnaire.r` | clinic-api's `client_credentials` client at payer-api (PAS submission and inquiry, CRD hooks, DTR `$questionnaire-package`) |
| `clinic.payer.decision-poll-interval` | `${PAS_DECISION_POLL_INTERVAL:1m}` | How often clinic-api looks for undecided prior authorizations due for a `Claim/$inquire` |
| `clinic.payer.decision-poll-max-interval` | `${PAS_DECISION_POLL_MAX_INTERVAL:1h}` | Longest delay between inquiries for one undecided request (doubles from the poll interval); a payer decision notification refreshes all pending requests at once |
| `clinic.payer.pas-submit-timeout` | `${PAS_SUBMIT_TIMEOUT:60s}` | PAS submission timeout |
| `clinic.payer.client-secret` | `${CLINIC_PAYER_CLIENT_SECRET}`; dev profile default `dev-only-clinic-api-client-secret` | Startup fails when empty |
| `clinic.payer.payer-id` | `praxis-health-plan` | Hooks are called only when the active Coverage's payor identifier (`http://praxis.clinic/fhir/identifier/payer`) is this payer; otherwise no patient data is sent |
| `clinic.payer.timeout` | `2s` | Connect and read timeout per payer-api call; on timeout, 5xx or connection error the order is saved with a "Coverage unknown" card, and the DTR documentation endpoints answer 503 |

---

## REST API Reference

Base URL: `http://localhost:9090`

### Auth (public)

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/auth/login` | `{username, password}` → `TokenResponse` (access 15 min + refresh 7 days) |
| `POST` | `/api/auth/refresh` | `{refreshToken}` → new `TokenResponse` |

Every other `/api/**` endpoint needs `Authorization: Bearer <accessToken>` (except the alert webhook). Each controller method has `@PreAuthorize("hasAuthority('<permission>')")`; `RolePermissions` maps roles to permissions — see `docs/10-auth.md`; `coverage:read` / `coverage:write` go to FRONT_DESK and CLINICIAN (and ADMIN); `message:read` / `message:write` go to CLINICIAN and ADMIN only. New endpoints must get a `@PreAuthorize` and a row in `AuthorizationMatrixTest`. `@WebMvcTest` controller tests use `@Import(SecurityConfig.class)` + `@WithRole(Role.ADMIN)`. Endpoints a patient may use for **their own** record add `or @patientAccess.isSelf(#id)` (`security/PatientAccess`, `patient_id` claim); message conversation endpoints add `or @patientAccess.ownsThread(#id)`, which answers 404 for another patient's conversation; `PATIENT` has no permissions of its own. Frontend auth (service, interceptor, guards) lives in `care-platform/libs/auth` (`@care-platform/auth`), configured per app with `provideAuth({...})`.

### CRUD — return response DTOs (`application/json`)

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/patients` | Register patient → `PatientResponse` |
| `GET` | `/api/patients/{id}` | Get patient → `PatientResponse` |
| `GET` | `/api/patients?name=&dob=` | Search patients → `PageResponse<PatientResponse>` |
| `POST` | `/api/encounters` | Record visit (optional `practitionerId`) |
| `GET` | `/api/encounters/{id}` | Get encounter |
| `GET` | `/api/encounters?patientId={id}` | List encounters |
| `POST` | `/api/vitals` | Record vitals → `ObservationResponse[]` — auto-evaluates conditions on creation |
| `GET` | `/api/vitals?patientId={id}` | All vitals for patient |
| `GET` | `/api/vitals?patientId={id}&type=weight` | Filter by type (`systolic`, `diastolic`, `weight`, `spo2`) |
| `POST` | `/api/practitioners` | Register practitioner |
| `GET` | `/api/practitioners/{id}` | Get practitioner |
| `POST` | `/api/conditions` | Record diagnosis |
| `GET` | `/api/conditions/{id}` | Get condition |
| `GET` | `/api/conditions?patientId={id}` | List conditions |
| `POST` | `/api/medications` | Record medication |
| `GET` | `/api/medications?patientId={id}` | List medications |
| `POST` | `/api/appointments` | Schedule appointment; calls CRD `appointment-book` (fails open) |
| `GET` | `/api/appointments?patientId={id}` | List appointments |
| `GET` | `/api/appointments?from=&to=&practitionerId=` | Schedule across patients with name, MRN and coverage status (`appointment:read`, no patient access) |
| `POST` | `/api/appointments/{id}/status` | booked → arrived, noshow or cancelled; arrived → fulfilled; else 422 (`appointment:write`) |
| `POST` | `/api/service-requests` | Place lab/imaging order; calls CRD `order-sign` and returns `coverage` + `cards[]` (fails open) |
| `GET` | `/api/service-requests/{id}` | Get order |
| `GET` | `/api/service-requests?patientId={id}&status=active` | List orders (optional status filter) |
| `GET` | `/api/orders/worklist?view=` | Orders across patients (`needs-action`, `awaiting-payer`, `open`, `completed`) with documentation and prior authorization status, from clinic data only (`clinical:read` and `priorauth:read`) |
| `GET` | `/api/service-requests/{id}/documentation` | DTR form from the payer's `$questionnaire-package`: saved answers, or prefilled from the chart (not stored) (`clinical:read`) |
| `PUT` | `/api/service-requests/{id}/documentation` | Save answers per linkId as the order's `in-progress` QuestionnaireResponse (`order:write`) |
| `POST` | `/api/service-requests/{id}/documentation/complete` | Check enabled required items, save as `completed` (`order:write`); 422 lists missing linkIds; a form with `signatureRequired` needs `signed: true` |
| `POST` | `/api/service-requests/{id}/documentation/evaluate` | The form with these answers, its calculated and `enableWhenExpression` results; nothing saved (`clinical:read`) |
| `POST` | `/api/prior-auths` | Submit an order for prior authorization and return its current status (`priorauth:write`) |
| `GET` | `/api/prior-auths?patientId={id}` | List tracked order authorizations for a patient with the decision due time while undecided (`priorauth:read`); an undecided request past it raises one "Decision overdue" Inbox alert |
| `POST` | `/api/diagnostic-reports` | Create report (auto-completes linked ServiceRequest) |
| `GET` | `/api/diagnostic-reports?patientId={id}` | List reports |
| `POST` | `/api/care-plans` | Create care plan |
| `GET` | `/api/care-plans?patientId={id}` | List care plans |
| `POST` | `/api/goals` | Create goal |
| `GET` | `/api/goals?patientId={id}` | List goals |
| `POST` | `/api/coverages` | Record insurance (`coverage:write`; finds or creates the payer Organization) |
| `GET` | `/api/coverages/{id}` | Get coverage (`coverage:read`) |
| `PUT` | `/api/coverages/{id}` | Replace coverage (`coverage:write`; `patientId` must match the beneficiary, else 422) |
| `GET` | `/api/coverages?patientId={id}` | List coverages (`coverage:read` or the patient themself) |

### Experience APIs — return `application/json` (flat DTOs, not FHIR)

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/dashboard/{patientId}` | Full clinical dashboard — partial-failure safe, `_warnings[]` on degraded sections |
| `GET` | `/api/patients/{id}/snapshot` | At-a-glance: active conditions, meds, latest vitals, alerts, active `coverage` (null when none) |
| `GET` | `/api/patients/{id}/trends?type=bp,spo2,weight&period=30d` | Chart-ready vitals series; `bp` returns paired systolic+diastolic |
| `GET` | `/api/patients/{id}/timeline?limit=20&before=2026-05-01&types=encounter,report` | Unified chronological event feed with cursor pagination |

### Alerts

| Method | Path | Description |
|---|---|---|
| `POST` | `/api/alerts/bp-subscription` | HAPI rest-hook webhook (empty body, `X-Alert-Secret` header required) — alerts clinicians via every `Notifier` (mock SMS log + `FlagNotifier`) on systolic BP above `systolic-critical`; alerts carry only Patient/Observation references |
| `GET` | `/api/alerts?status=active` | Stored alerts (FHIR `Flag`) newest first → `PageResponse<AlertResponse>` (`alert:read`) |
| `POST` | `/api/alerts/{id}/acknowledge` | Mark an alert inactive → `AlertResponse` (`alert:write`) |

### Messages

In-app only (no SMS or email). Each message is a FHIR `Communication` (category `message-category#patient-message`); replies set `inResponseTo` to the first message, whose `thread-status` extension is `open` or `resolved`. For a patient the sender and subject always come from the token.

| Method | Path | Description |
|---|---|---|
| `GET` | `/api/messages/threads?status=&patientId=` | Conversation summaries, newest first (`message:read`, or a patient for their own; another `patientId` → 404) |
| `GET` | `/api/messages/threads/{id}` | Conversation with messages; sets `received` on the reader's unread messages (`message:read` or `@patientAccess.ownsThread`) |
| `POST` | `/api/messages/threads` | Start a conversation (`message:write`, or a patient) |
| `POST` | `/api/messages/threads/{id}/replies` | Reply; a patient reply reopens a resolved conversation (`message:write` or `ownsThread`) |
| `POST` | `/api/messages/threads/{id}/read` | Mark the reader's unread messages received (`message:read` or `ownsThread`) |
| `POST` | `/api/messages/threads/{id}/resolve` | Resolve (`message:write`; patients get 403) |
| `GET` | `/api/messages/unread-count` | `{unreadCount}` for the reader (`message:read`, or a patient) |

---

## Frontend Conventions (Angular / care-platform)

### Stack
- Angular 21, Angular Material M3 (`@angular/material ~21.2.0`)
- Nx monorepo (`npx nx` for all tasks)
- Allow at most one parent-relative level in source imports. Use path aliases or `@care-platform/*` libraries for deeper imports and `repoPath('folder/…')` to locate repository files in seed and e2e code.
- Prettier enforced via Husky pre-commit hook
- UI/UX design decisions use the `/ui-ux-pro-max` skill — invoke it for new screens, component design, layout, color, and accessibility work

### State management & data flow (RxJS-first)

**Rule:** All async operations use RxJS. `signal()` is only for synchronous UI state (toggle open/closed, active tab, density). Never use manual `.subscribe()` + `signal.set()` pairs for HTTP calls.

**The standard pattern:**
```typescript
// ✅ correct — RxJS stream → toSignal() at template boundary
readonly patients = toSignal(
  this.svc.getPatients().pipe(
    catchError(() => of(null)),
    startWith(null),           // null = skeleton state
  ),
);

// ❌ wrong — manual subscribe + signal pair
ngOnInit() {
  this.svc.getPatients().subscribe({
    next: p => this.patients.set(p),
    error: () => this.error.set(true),
  });
}
```

**Key operators and when to use them:**

| Operator | Use case |
|---|---|
| `switchMap` | User input changes a fetch (period picker, route params) — cancels prior in-flight request |
| `combineLatest` | Derived state from 2+ streams (filter + data list → filtered list) |
| `scan` | Append-only accumulation (infinite scroll page merging) |
| `debounceTime(250)` | Search inputs — wait for typing to pause before fetching |
| `distinctUntilChanged()` | Prevent duplicate HTTP calls when value hasn't changed |
| `shareReplay(1)` | Route param stream shared by multiple child streams without re-executing |
| `catchError(() => of(null))` | Per-stream error isolation — one panel failing doesn't block others |
| `startWith(null)` | Initial `null` emission drives skeleton loading state |
| `takeUntilDestroyed()` | Auto-cleanup on component destroy — no manual `ngOnDestroy` needed |
| `toSignal()` | Bridge Observable → template. Use `initialValue: null` for skeleton state |
| `toObservable()` | Bridge signal → stream when signal-owned state feeds a `switchMap` |

**What stays as plain `signal()`:** `expandedId`, `activeFilter`, `density`, `theme`, `isDragging` — anything that is synchronous, local, and never drives an HTTP call directly. If a signal feeds a `switchMap`, convert it with `toObservable()`.

**Subscription cleanup:** Use `takeUntilDestroyed()` from `@angular/core/rxjs-interop` for any `.subscribe()` that cannot be replaced with `toSignal()` (e.g. imperative Material DataSource wiring). Never implement `ngOnDestroy` just to unsubscribe.

### Two-app model
| | `clinician-app` | `patient-app` |
|---|---|---|
| Density | `-1` (compact) | `0` (comfortable) |
| Nav | `mat-sidenav` persistent sidebar | `mat-tab-nav-bar` bottom tabs |
| Data display | `mat-table` + `matSort` + `matPaginator` | `mat-card` stacked list |
| Forms | Reactive forms, validate `on blur` | `mat-stepper` linear flow |

### Design system rules
- **Never reimplement Angular Material components.** No custom button heights, input styles, or card borders via raw CSS.
- All overrides go through `mat.define-theme()` or Angular Material's supported CSS custom property API. Never target `.mdc-*` internal classes.
- SCSS tokens are `$cp-{category}-{modifier}` (e.g. `$cp-blue-500`, `$cp-space-4`). No raw hex in component SCSS — use tokens.
- CSS utility classes: `.cp-{purpose}` prefix only.
- Status badges: `.cp-status-badge--success/warning/critical/info` — used for inline chips only. Full notifications use `MatSnackBar`.
- Monospace class `.cp-font-mono` for vital readings, lab values, IDs.
- Angular component selectors: `cp-{name}`. Component classes: `Cp{Name}Component`.
- Nx library imports: `@care-platform/{lib}`.
- Dark mode via `[data-theme="dark"]` on `<html>` — toggled by `ThemeService`, respects `prefers-color-scheme`.

### Component styling pattern

**What belongs in a component `.scss` file:**
- Structural/layout styles only: flex, grid, positioning, width, height, padding, gap.
- Never colors, font families, or font sizes — those come from Material system tokens or global utilities.

**Colors — two token namespaces, clear rules on which to use:**

- **`var(--mat-sys-*)`** — use when overriding or extending an Angular Material component's own surface (e.g. a card's internal border, a drawer's background). These tokens are generated by `mat.define-theme()` and stay in sync with the M3 palette.
- **`var(--px-*)`** — use for everything outside Material components: layout panel backgrounds, card surfaces, borders, text colors, clinical accent colors, shadows. These are defined in the `--px-*` block in `styles.scss` and handle dark mode automatically.
- **Never use raw hex in component SCSS.** If neither token fits, add a new `--px-*` entry to `styles.scss`.

```scss
// correct — Material component surface
border-right: 1px solid var(--mat-sys-outline-variant);

// correct — layout / clinical surface (outside Material components)
background: var(--px-surface);
color: var(--px-text-muted);
border: 1px solid var(--px-border);

// wrong — raw hex
border-right: 1px solid #e2e8f0;
color: #334155;

// wrong — never do this
border-right: 1px solid #e2e8f0;
color: #334155;
```

**Global utilities — apply in templates, never redeclare in component SCSS:**
- `.cp-font-mono` — monospace for vitals, lab values, IDs
- `.cp-status-badge--{success|warning|critical|info}` — inline status chips
- `.cp-skip-link` — skip-to-content link
- `.cp-patient-content` — max-width container for patient app
- These are defined once in each app's `styles.scss`. Use them as HTML classes, don't copy into component files.

**`::ng-deep` — structural layout only:**
```scss
// permitted — reaching Material's generated wrapper for layout
::ng-deep .mat-drawer-content { display: flex !important; flex-direction: column; }

// not permitted — theming/color override
::ng-deep .mat-mdc-button { background: blue; }
```

**`!important` — Material specificity overrides only, with comment:**
```scss
// permitted — overcoming Material's component specificity for active state
:host ::ng-deep .nav-item--active {
  background: var(--mat-sys-secondary-container) !important; // needs !important to override mat-list-item base
}
```

**Dark mode — never add manually in component SCSS:**
- Handled automatically by `[data-theme='dark']` + `mat.all-component-themes()` in `styles.scss`.
- If you use `var(--mat-sys-*)` tokens, dark mode works for free.

**BEM naming:**
- App-specific: `.app-{block}`, `.app-{block}__{element}`, `.app-{block}--{modifier}`
- Shared lib components: `.cp-{name}` prefix

**Spacing — 4px grid, no arbitrary values:**
- Use: 4, 8, 12, 16, 24, 32, 48, 64 px
- Will be replaced by `$cp-space-*` tokens when `libs/design-system` is created

### Status
- **clinician-app**: login, Today (landing page; front desk sees the day's visits only), schedule, orders worklist, patient roster, 3-panel patient dashboard (snapshot, timeline, care panel with trend charts), Inbox with alerts and patient messages (unread count on the nav badge and a Today card).
- **patient-app**: login, home, vitals with charts and recording, care team messages (unread dot on the tab), profile.
- **payer-app**: login (`reviewer` / `payeradmin`, dev only), top bar shell, prior authorization review queue, member search and detail (coverage, plan, prior auth history); Directory searches published Plan-Net providers, and Metrics shows prior authorization outcomes and median decision time.
- **libs/design-system, libs/ui, libs/shared**: Defined in `docs/08-design-system.md` but not yet created; each app keeps its own `styles.scss` tokens.

---

## Project Status

**Backend (clinic-api):** 12 FHIR resource types (Coverage added for the payer work, with US Core profiles on the mappers), 4 experience APIs, clinical intelligence layer (auto-condition detection, goal progress), JWT auth with role → permission RBAC and patient self-access, high BP alerts via FHIR Subscriptions stored as `Flag`s, Prometheus metrics.

**Frontend (care-platform):** clinician-app, patient-app and payer-app share `libs/auth`. The cross-app Cypress journey verifies the prior authorization flow through all three apps.

**Seed data:** `apps/seed-demo-data` — 8 idempotent patient profiles, each in its own `.feature` file.

**Payer:** CRD, DTR, PAS and CDex support the prior authorization flow. PDex covers Patient Access, Provider Access, clinic import and Payer-to-Payer (HRex member match with consent, then a consented export). Plan-Net and Drug Formulary publish the provider and medication catalogs. See the [test strategy](docs/16-payer-test-strategy.md#4-known-conformance-gaps) for Inferno findings and the [roadmap](docs/roadmap/payer-davinci.md) for follow-ups.

**Open items:** CORS config (the apps use the dev-server proxy); `libs/design-system`, `libs/ui`, `libs/shared`.

---

## Key Rules (do not violate)

1. FHIR types (`org.hl7.fhir.*`) never appear in controllers or DTOs. `ArchitectureTest` (ArchUnit) fails `./mvnw verify` otherwise.
2. Spring Boot never queries PostgreSQL directly — all data access goes through HAPI FHIR REST.
3. Do not reimplement Angular Material components with custom SCSS.
4. One shared `IGenericClient` bean (thread-safe). `IParser` instances are per-request (not thread-safe).
5. All request bodies annotated with `@Valid` at the controller.
6. Error responses are `{ "status": int, "message": String }` plain JSON, not FHIR OperationOutcome.
