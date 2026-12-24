# Clinic FHIR System

[![CI](https://github.com/samarthshubham/clinic-fhir-system/actions/workflows/ci.yml/badge.svg)](https://github.com/samarthshubham/clinic-fhir-system/actions/workflows/ci.yml)

> **License notice:** This repository is provided for **viewing and evaluation purposes only.**
> No permission is granted to copy, modify, distribute, sublicense, or use the code in any form
> without explicit written permission from the author. See [LICENSE](./LICENSE) for full terms.

A production-style, FHIR-compliant clinical management system for a small clinic. Built for learning and portfolio purposes using Java 25, Spring Boot, HAPI FHIR, and Angular 21.

## Architecture

```
Angular (care-platform/)
        ↓  REST JSON  (proxy → localhost:9090)
clinic-api  (Spring Boot — business logic, DTO↔FHIR mapping)
        ↓  FHIR REST (HTTP/JSON)
HAPI FHIR JPA Server  (FHIR resource storage + validation)
        ↓  JPA/JDBC
PostgreSQL 15  (managed entirely by HAPI)
```

The payer app uses payer-api on port 9095. Payer-api publishes its own
FHIR R4 and CDS Hooks endpoints and stores payer data in a separate HAPI
instance on port 8081. The two Spring services exchange data through those
interfaces. [Payer architecture](./docs/11-payer-architecture.md)

## Repository Layout

| Folder | Stack | Purpose |
|---|---|---|
| `clinic-api/` | Java 25, Spring Boot 3.5 | Backend REST API + FHIR integration |
| `payer-api/` | Java 25, Spring Boot 3.5 | Staff JSON API, CDS Hooks and Da Vinci FHIR operations |
| `care-platform/` | Angular 21, Nx monorepo | `clinician-app` · `patient-app` · `payer-app` · `seed-demo-data` · e2e suites (`*-e2e`) · libs `auth`, `e2e-support` |
| `infra/` | Docker Compose | HAPI FHIR JPA Server, the payer HAPI FHIR server with the Da Vinci IGs, PostgreSQL 15, Prometheus and Grafana |
| `docs/` | Markdown | Architecture, API reference, design docs |

---

## Quick Start

### Prerequisites

- Java 25
- Docker Desktop
- Node.js 22 (the version used in CI)

### Clone and install hooks

```bash
git clone <repo-url>
cd clinic-fhir-system
npm install   # installs Husky pre-commit hooks
npm --prefix care-platform ci
chmod +x dev.sh swagger.sh clinic-api/mvnw payer-api/mvnw clinic-api/seed-data/load.sh
```

### Start everything

```bash
./dev.sh           # restart (default) — stops anything running, then starts fresh
./dev.sh start     # start only if nothing is running
./dev.sh stop      # stop all services
./dev.sh restart   # stop then start
```

The script starts the development services and waits for payer HAPI metadata before reporting readiness.

| Service | URL |
|---|---|
| PostgreSQL 15 | `localhost:5432` |
| HAPI FHIR JPA Server | `http://localhost:8080/fhir` |
| Payer HAPI FHIR server (Da Vinci IGs) | `http://localhost:8081/fhir` |
| clinic-api (Spring Boot) | `http://localhost:9090` |
| payer-api (Spring Boot) | `http://localhost:9095` |
| clinician-app (Angular) | `http://localhost:4200` |
| patient-app (Angular) | `http://localhost:4300` |
| payer-app (Angular) | `http://localhost:4400` |
| Swagger UI with a Clinic API / Payer API selector | `http://localhost:8082` |
| Prometheus | `http://localhost:9091` |
| Grafana | `http://localhost:3000` (login `admin` / `admin`) |

Grafana loads the **Clinic → clinic-api** dashboard (request rate, p50/p95/p99 latency, 4xx and 5xx rates per endpoint) and a 5xx error rate alert from `infra/grafana/`. Prometheus scrapes `http://localhost:9090/actuator/prometheus` every 5s. The `admin` / `admin` login is for local development only; skip the password change prompt on first login.

The first payer HAPI start installs its pinned implementation guides.
Allow up to ten minutes on a fresh database. Once `dev.sh` reports ready,
seed both stores from a separate terminal.

```bash
cd care-platform
npx nx run seed-demo-data:seed
```

Open **Payer API** in the Swagger selector to browse the wire reference.
Use curl or the [seeded Postman examples](./payer-api/integration-tests/README.md)
to call payer-api directly.

### Demo logins (dev only)

The API, clinician-app and patient-app require a login. These accounts live in the `dev` Spring profile (`clinic-api/src/main/resources/application-dev.yaml`), which `./mvnw spring-boot:run` and `dev.sh` turn on automatically. In development builds, each app's login page has one-click buttons for its demo accounts.

| Username | Password | Role | Can |
|---|---|---|---|
| `admin` | `Admin#2026` | `ADMIN` | everything, including registering practitioners |
| `clinician` | `Clinician#2026` | `CLINICIAN` | all clinical reads and writes |
| `frontdesk` | `FrontDesk#2026` | `FRONT_DESK` | register patients, book appointments; no clinical data |
| `tony` | `Tony#2026` | `PATIENT` (Tony Stark) | patient-app (`localhost:4300`): only his own record and vitals |
| `priya` | `Priya#2026` | `PATIENT` (Priya Nair) | patient-app: only her own record and vitals |
| `e2e-patient` | `E2ePatient#2026` | `PATIENT` (`e2e-patient-1`) | e2e suite only: its patient is created and deleted by the tests |
| `e2e-patient-2` | `E2ePatient#2026` | `PATIENT` (`e2e-patient-2`) | e2e suite only: used to check one patient cannot read another |

A packaged jar (`java -jar`) does not use the `dev` profile, so it has no demo users and refuses to start until `CLINIC_JWT_SECRET` (at least 32 bytes) and `CLINIC_ALERTS_WEBHOOK_SECRET` are set; provide real users through `clinic.auth.users`. Production builds of both apps swap the quick-login accounts for an empty list (`fileReplacements`), so the passwords never reach the bundle. For clinic API authentication, see [Clinic authentication](./docs/10-auth.md).

The payer app has its own dev quick-login buttons. **Reviewer** (login
`reviewer`, role `UM_REVIEWER`) can request documents and decide prior
authorizations. **Payer admin** (login `payeradmin`, role `PAYER_ADMIN`)
can read the queue, member records, directory and metrics. The payer app
uses payer-api staff credentials. System and member FHIR access uses
`/oauth/token`. [Payer authentication](./docs/15-payer-auth.md)

> **First boot:** HAPI FHIR takes up to ~5 minutes to initialize on a fresh volume. Subsequent starts are much faster.

Logs are written to `./logs/` in plain text (no ANSI codes). Press **Ctrl+C** in the `dev.sh` terminal to stop all services cleanly — it kills background processes and runs `docker compose down`.

To follow a service live, open a dedicated terminal for each one you care about:

**Terminal 1 — HAPI FHIR (Docker)**
```bash
docker compose -f infra/docker-compose.yml logs -f hapi-fhir
```

**Terminal 2 — Spring Boot backend**
```bash
tail -f logs/clinic-api.log
```

**Terminal 3 — Angular clinician app**
```bash
tail -f logs/clinician-app.log
```

**Terminal 4 — Angular patient app**
```bash
tail -f logs/patient-app.log
```

---

## Manual Start (alternative)

If you prefer to start services individually:

**1. Infrastructure**
```bash
docker compose -f infra/docker-compose.yml up -d
```
HAPI FHIR takes ~60–90s to initialize. Check health:
```bash
docker compose -f infra/docker-compose.yml ps
```

**2. Backend**
```bash
cd clinic-api && ./mvnw spring-boot:run
```

**3. Frontend**
```bash
cd care-platform
npx nx serve clinician-app --port=4200
npx nx serve patient-app --port=4300   # in a second terminal
```

**Stop infrastructure:**
```bash
docker compose -f infra/docker-compose.yml down      # stop, keep data
docker compose -f infra/docker-compose.yml down -v   # stop and wipe data
```

---

## Code Formatting

The pre-commit hook formats staged files automatically on every `git commit`.

To format manually:

```bash
# Java (Google style via Spotless)
cd clinic-api && ./mvnw spotless:apply

# Angular (Prettier — run from care-platform/)
npx nx run clinician-app:lint --fix
```

## Tests and Coverage

```bash
cd clinic-api && ./mvnw verify                                          # JaCoCo report: clinic-api/target/site/jacoco/index.html
cd care-platform && npx nx test clinician-app --coverage --watch=false  # report: care-platform/coverage/clinician-app/
cd care-platform && npx nx test seed-demo-data --coverage
cd care-platform && npx nx test auth --coverage --watch=false
```

`./mvnw verify` fails if backend line coverage drops below 90% (JaCoCo) or if a FHIR type leaks into a controller or DTO (`ArchitectureTest`, ArchUnit).

### End-to-end suite

Cucumber scenarios (Cypress + `@badeball/cypress-cucumber-preprocessor`) run against the real stack: clinic-api, HAPI FHIR and PostgreSQL. They live in `care-platform/apps/clinician-app-e2e` and `care-platform/apps/patient-app-e2e`; shared steps and cleanup tasks are in `care-platform/libs/e2e-support`.

Start the stack (`./dev.sh`, or compose plus `./mvnw spring-boot:run`), then:

```bash
cd care-platform
NX_DAEMON=false npx nx run-many -t e2e -p clinician-app-e2e patient-app-e2e --parallel=1
NX_DAEMON=false npx nx e2e clinician-app-e2e --env tags=@api       # API scenarios only (@api, @ui or @journey)
```

Nx serves clinician-app (`:4200`) and patient-app (`:4300`) for the UI scenarios. The HTML report is written to `reports/cucumber-report.html` in each e2e project.

| Layer | Project | Covers |
|---|---|---|
| `@api` | clinician-app-e2e | patients, practitioners, encounters, vitals, auto-detected hypertension and hypoxemia, conditions, medications, care plans, goals, service requests, diagnostic reports, appointments, snapshot alerts, dashboard, trends, timeline paging, alerts, login/refresh, 401/403 per role, 503 when HAPI is down |
| `@api` | patient-app-e2e | a patient reads and records only their own data |
| `@ui` | both | sign-in, roster, patient chart, role-based navigation, recording vitals in patient-app |
| `@journey` | clinician-app-e2e | the patient records BP in patient-app and the clinician sees the reading, diagnosis and Inbox alert in clinician-app; the patient and the care team message each other |

Each scenario creates its own test patients (family name `E2E-...`, or the `e2e-patient` / `e2e-patient-2` dev logins) and a spec's data is deleted when all its scenarios pass; after a failure the data is kept for inspection and swept at the start of the next run. The 503 scenario stops and restarts the `clinic-hapi-fhir` container. A dashboard section failing on its own cannot be triggered from outside the API, so that stays covered by the unit tests. The `e2e` GitHub workflow runs the suite on pull requests that touch `clinic-api` or `care-platform`.

---

## Pull Request Checks

A pull request can be merged into `main` only when:

- **CI passes**: formatting, backend tests with a 90% overall line-coverage floor, frontend tests (clinician-app, seed-demo-data, auth) and build, lint of all of clinician-app and `auth`, and lint of changed files in the other apps.
- **Changed lines are at least 70% covered by tests** (`coverage-gate`, using [diff-cover](https://github.com/Bachmann1234/diff_cover)), for backend and frontend. The job summary lists any uncovered new lines.
- **The e2e suite passes** (`e2e` workflow) when the PR touches `clinic-api` or `care-platform`.

Claude Code also reviews pull requests on every push and leaves inline comments on any issues it finds. Each run reviews only the non-merge commits added since the last review (tracked in a sticky PR comment by `.github/scripts/review-state.sh`). The review is advisory: address the comments, then merge. Draft PRs and PRs with `WIP` in the title are skipped.

- Mention `@claude` in a PR or issue comment to ask a question or request a change.
- Comment `@claude review` to request another review after new commits.

---

## Features

- Patients, practitioners, encounters, conditions, medications, appointments, lab/imaging orders and reports, care plans and goals (FHIR R4 resources via HAPI FHIR)
- Vitals — blood pressure, weight, SpO2, heart rate, temperature (FHIR `Observation` with LOINC codes); hypertension and hypoxemia are diagnosed automatically from new readings
- Experience APIs for the UI: partial-failure-safe dashboard, snapshot, chart-ready trends and a paged timeline
- `clinician-app`: a Today page, the schedule, the orders worklist, patient roster with search, a 3-panel patient dashboard (snapshot, timeline, care plan with trend charts) and an Inbox for alerts and patient messages
- `patient-app`: patients sign in to see their own vitals and charts, record readings and manage their profile
- JWT login with role-based access control (`ADMIN`, `CLINICIAN`, `FRONT_DESK`, `PATIENT` limited to their own record) — see [auth](./docs/10-auth.md)
- Clinician alerts for critical systolic BP via FHIR Subscriptions: stored as FHIR `Flag`s, shown in the clinician-app Inbox with a live badge, plus a mock SMS in the log — see [demo](./docs/09-bp-alerts-demo.md)
- Prometheus metrics and Grafana dashboards for clinic-api
- Cucumber-driven seed data app — 8 idempotent patient profiles with relative dates (`seed-demo-data`)
- Cucumber end-to-end suite covering the API and both apps

## Tech Stack

| Layer | Technology |
|---|---|
| Backend | Java 25, Spring Boot 3.5, Spring Security (JWT), HAPI FHIR Client 7.4 |
| FHIR Server | HAPI FHIR JPA Server v7.4.0 (R4) |
| Database | PostgreSQL 15 (owned by HAPI) |
| Frontend | Angular 21, Angular Material M3, Nx monorepo |
| Observability | Micrometer, Prometheus, Grafana |
| Testing | JUnit 5, ArchUnit, JaCoCo, Vitest, Cypress + Cucumber |
| Infra | Docker Compose, GitHub Actions |

---

## Docs

See [`docs/`](./docs) for full system design:

- [Architecture](./docs/00-architecture.md)
- [Module Design](./docs/01-module-design.md)
- [API Design](./docs/02-api-design.md)
- [FHIR Mapping](./docs/03-fhir-mapping.md)
- [Key Flows](./docs/04-key-flows.md)
- [Database Internals](./docs/05-database.md)
- [MVP Plan](./docs/06-mvp-plan.md)
- [Best Practices](./docs/07-best-practices.md)
- [Design System](./docs/08-design-system.md)
- [High BP Alerts Demo](./docs/09-bp-alerts-demo.md)
- [Authentication & RBAC](./docs/10-auth.md)
- [Clinic OpenAPI reference](./docs/openapi.yaml)
- [Payer architecture](./docs/11-payer-architecture.md)
- [Prior authorization with CRD, DTR, PAS and CDex](./docs/12-prior-auth-crd-dtr-pas.md)
- [PDex Patient and Provider Access](./docs/13-payer-data-exchange-pdex.md)
- [Plan-Net directory and drug formulary](./docs/14-directory-formulary.md)
- [Payer OpenAPI reference](./payer-api/openapi.yaml)
- [Payer authentication](./docs/15-payer-auth.md)
- [Payer test strategy](./docs/16-payer-test-strategy.md)

---

## License

**Proprietary Evaluation License** — Copyright (c) 2026 samarthshubham (Shubham Samarth). All rights reserved.

This repository is provided for viewing and evaluation purposes only. No permission is granted to copy, modify, distribute, sublicense, or use this code in any form without explicit written permission from the author.

See [LICENSE](./LICENSE) for full terms. For permissions, contact: shubhamsamarth.dev@gmail.com
