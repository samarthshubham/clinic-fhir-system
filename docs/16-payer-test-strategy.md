# Payer test strategy

How the payer and Da Vinci work is tested, and where test data comes from. Every roadmap story lists the test levels it needs ("Tests:" in [the roadmap](roadmap/payer-davinci.md)). The `roadmap-review` check fails a PR when a required level is missing.

## 1. Test levels

| Level | Where | What it proves | Tooling |
|---|---|---|---|
| **unit** | payer-api, clinic-api | rules, adjudication, the SLA clock, scope checks, mappers, bundle builders | JUnit 5, Mockito |
| **web slice** | both APIs | JSON endpoints, `@PreAuthorize`, the `{status, message}` error shape | `@WebMvcTest` + `@Import(SecurityConfig.class)` + `@WithRole` |
| **authorization matrix** | both APIs | every endpoint × role, plus payer scopes, member compartment, opt-out and consent | `AuthorizationMatrixTest` |
| **ArchUnit** | both APIs | FHIR types only where ADR 0002 allows them | ArchUnit |
| **interop server** | payer-api | FHIR operations (`$submit`, `$inquire`, `$questionnaire-package`, `$member-match`, `$submit-attachment`) and CDS Hooks over real HTTP | `@SpringBootTest(webEnvironment = RANDOM_PORT)` + HAPI `IGenericClient`; the payer HAPI client is mocked |
| **HTTP client** | clinic-api | CRD timeout and fail-open, PAS retries, the `$inquire` fallback | Spring `MockRestServiceServer` |
| **contract** | both | both sides agree on the wire format: clinic-api's output equals the golden file, and payer-api accepts it | shared golden fixtures (§2) |
| **profile validation** | CI job `ig-validate` (`.github/scripts/ig-validate.sh`) | golden fixtures and mapper output (`target/fhir-out/`, uploaded by the `backend` and `payer-api` jobs) conform to US Core and the Da Vinci profiles | HL7 `validator_cli.jar`, pinned by version and SHA-256, with the `-ig` packages from `infra/docker-compose.yml` and tx.fhir.org |
| **frontend unit** | each app | the Questionnaire renderer (driven by real fixtures), CRD cards, queue sorting, prior auth status | Vitest, 90% line floor |
| **API e2e** | `payer-app-e2e` `@api` | payer-api against the running stack (`e2e.yml` starts both HAPI servers, both APIs and all three e2e suites) | Cucumber + `libs/e2e-support` |
| **UI e2e** | `@ui` in each e2e app | screens behave correctly | Cypress + Cucumber |
| **journey e2e** | `@journey @payer` | the end-to-end goal in roadmap §3, across three apps and two APIs | Cypress + Cucumber |
| **conformance** | `infra/inferno/` + nightly workflow (E8-S1) | IG conformance for CRD, DTR, PAS, PDex, Plan-Net and Formulary. A story that lists its kit is checked when E8-S1 runs it; until then the story delivers the other levels | Inferno Da Vinci test kits |

The existing gates still apply, extended to payer-api and payer-app:

- 90% line coverage per module.
- 70% coverage of changed lines (`diff-cover` in `ci.yml`).
- Spotless and Prettier.

## 2. Test data tiers

1. **Unit fixtures.** Small hand-written JSON next to the test that uses it.
2. **Golden fixtures** in `fixtures/davinci/{provider,crd,dtr,pas,cdex,pdex,plan-net,formulary}/`.
   - They start from the official IG examples and are adapted to the demo identities.
   - Both Maven modules load them as test resources. clinic-api tests check that what it *builds* equals the golden file; payer-api tests check that it *accepts* the golden file and answers with the golden response.
   - The `ig-validate` job validates every file.
   - Changing a golden file is a contract change, and the PR has to say so.
3. **Demo seed** in `apps/seed-demo-data`: idempotent Gherkin features.

   | Feature | Seeds |
   |---|---|
   | `payer-plans.feature` | Praxis Health Plan, two `InsurancePlan`s |
   | `payer-partners.feature` | Northwind Mutual, the new payer in the Payer-to-Payer demo |
   | `payer-members.feature` | member `Patient` + `Coverage` in the payer HAPI, matching `Coverage` in the provider HAPI |
   | `payer-terminology.feature` | CodeSystems, ValueSets, Libraries and DTR Questionnaires from `terminology/` |
   | `payer-questionnaires.feature` | checks `$questionnaire-package` finds each seeded Questionnaire |
   | `payer-claims-history.feature` | EOBs, remapped from the Synthea bundles in `clinic-api/seed-data` |
   | `payer-attribution.feature` | ATR `Group`s, one opted-out member |
   | `payer-directory.feature` | Plan-Net directory, including the clinic's practitioners |
   | `payer-formulary.feature` | formulary for the drugs in the seed profiles |

4. **Outcome matrix.** Each demo patient owns one prior auth outcome (roadmap §5), so every branch can be seeded and demoed: no PA, auto-approved, pended → docs → approved, expedited, denied with reason, SLA breached, emergency exempt, and inactive coverage.

The journey e2e creates its own patient and order, so it never depends on, or changes, the demo seed. `libs/e2e-support` cleanup removes what it created on both HAPI servers.

## 3. Rules for test data

- Fictional people and organizations only. Member ids `PHP-#####`; NPIs that pass the Luhn check but belong to nobody.
- Only a handful of CPT codes (AMA-licensed); prefer HCPCS, LOINC and SNOMED.
- Relative dates through `date-helpers.ts`, so the data never goes stale. Time-dependent logic (SLA deadlines) takes an injected `Clock` in tests.
- No real credentials. Demo accounts and client secrets live in dev-only config.

## 4. Known conformance gaps

The [Inferno runbook](../infra/inferno/README.md) identifies which official suites and guide versions the conformance workflow executes. Each known product gap links to its issue.

| IG | Gap | Issue |
|---|---|---|
| CRD | Hook calls authenticate using the payer-issued SMART token. The CRD kit signs hook requests with its own client key and requires an explicitly trusted JWKS registration. | [#179](https://github.com/samarthshubham/clinic-fhir-system/issues/179) |
| CRD | The discovery suite rejects the configuration options on primary hooks. | [#180](https://github.com/samarthshubham/clinic-fhir-system/issues/180) |
| SMART | Not a goal: the Backend Services group's `well_known_capabilities_stu2` test expects SMART App Launch (`authorization_endpoint`, the `authorization_code` grant and `S256`). payer-api implements Backend Services only, and SMART 2.2 requires `authorization_endpoint` only with the launch capabilities. | [#181](https://github.com/samarthshubham/clinic-fhir-system/issues/181) |
| DTR | The payer declares only the DTR operations it implements. `Questionnaire/$next-question` (adaptive forms) and `ValueSet/$expand` are not implemented, so the DTR discovery group still reports them missing; roadmap story E9-S13 adds them. | [#210](https://github.com/samarthshubham/clinic-fhir-system/issues/210) |
| DTR | The Questionnaire must-support tests still miss `enableWhenExpression` and base elements the forms don't use yet: reference, attachment and quantity items, hidden, read-only and prefixed items, calculated, candidate and context expressions, `alternativeExpression`, `lookupQuestionnaire`, `itemPopulationContext`, `signatureRequired`, `terminologyServer`, `enableBehavior`, `initial` values and answer options with exclusive, reference or XHTML values. The clinic DTR client renders few of them, so the forms gain them together with client support (E9-S14). | [#211](https://github.com/samarthshubham/clinic-fhir-system/issues/211), [#182](https://github.com/samarthshubham/clinic-fhir-system/issues/182) |
| DTR | Clinic-api evaluates package CQL Libraries for `text/cql` and `text/cql-identifier` expressions that name a Library statement, with data from the form's `x-fhir-query` variables. Only the MRI form uses CQL so far; Condition is the only supported data requirement. The Libraries carry no compiled ELM, so the kit's ELM checks fail until E9-S15. See [ADR 0005](adr/0005-prepopulation-fhirpath-first.md). | [#80](https://github.com/samarthshubham/clinic-fhir-system/issues/80), [#212](https://github.com/samarthshubham/clinic-fhir-system/issues/212) |
| PAS | The kit found unresolved Bundle references and invalid fixture fullUrls. The client-managed subscription scenario needs coverage beyond the internal clinic notification path. | [#187](https://github.com/samarthshubham/clinic-fhir-system/issues/187) |
| PDex | The official payer suite runs the HRex member match as the `northwind-mutual` partner. Its consent fixture covers October 2026 to March 2027, so it expires (E9-S17). Bulk `Group/$multi-member-match` is not on the roadmap. | [#100](https://github.com/samarthshubham/clinic-fhir-system/issues/100), [#207](https://github.com/samarthshubham/clinic-fhir-system/issues/207) |
| PDex | Member-scoped Patient search and read pass. Provenance reverse inclusion and synthetic must-support coverage need work. | [#183](https://github.com/samarthshubham/clinic-fhir-system/issues/183) |
| Plan-Net | Several chained directory searches and seeded must-support examples need verification against Plan-Net 1.2.0. The 1.1.0 suite also reports profile validation failures. | [#186](https://github.com/samarthshubham/clinic-fhir-system/issues/186) |
| Formulary | Payer metadata needs the server canonical in `CapabilityStatement.instantiates`. The 2.0.1 kit found older-profile validation and example coverage gaps. | [#185](https://github.com/samarthshubham/clinic-fhir-system/issues/185) |
| TLS | The conformance environment serves the payer over HTTP. A trusted HTTPS endpoint is needed for the kit's transport tests. | [#184](https://github.com/samarthshubham/clinic-fhir-system/issues/184) |

The released PDex, Plan-Net and Drug Formulary suites test earlier versions than the project's declared versions. Keep the native validator on PDex 2.2.0, Plan-Net 1.2.0 and Drug Formulary 2.1.0. Inferno uses HTTP for the internal synthetic environment, so TLS results describe that environment.
