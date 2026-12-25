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
   - The `ig-validate` job validates every file. The validator evaluates `enableWhenExpression` only in FHIRPath and stops on the CQL that DTR requires, so a QuestionnaireResponse to a form with a CQL `enableWhenExpression` (the echocardiogram) is validated against its profiles in a second run without the form; clinic-api's `DtrService` tests check those answers against the form.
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

The [Inferno runbook](../infra/inferno/README.md) identifies which official suites and guide versions the conformance workflow executes. Each known product gap links to its issue. The workflow passes only while its failures match the [known failure list](../infra/inferno/README.md#known-failures).

| IG | Gap | Issue |
|---|---|---|
| CRD | The discovery suite rejects the configuration options on primary hooks. | [#180](https://github.com/samarthshubham/clinic-fhir-system/issues/180) |
| CRD | Validator problem: the appointment-book `service_response_validation` check validates the whole hook response against the CRD `CRDHooksResponseBase` logical model, and there the validator evaluates `ref-1` on the returned Appointment without its contained resources (it reports `ids:` empty), so both contained participants fail. The request contains the Patient and Practitioner because the participant slices of `profile-appointment-no-order` are discriminated by `actor.resolve()` and `profile-bundle-appointment` allows only Appointments in `context.appointments`. Validated on its own, the same Appointment passes `ref-1` in the kit's Coverage Information system action check and in ig-validate. The payer returns the request's Appointment with only the coverage-information extension added (CRD 2.2.1 resp-37), and that check passes. It compares arrays sorted by their JSON text and re-serializes the request's contained resources with `id` first, so the contained ids (`patient`, `practitioner`) sort in the same order as their resource types. | [#242](https://github.com/samarthshubham/clinic-fhir-system/issues/242) |
| SMART | Not a goal: the Backend Services group's `well_known_capabilities_stu2` test expects SMART App Launch (`authorization_endpoint`, the `authorization_code` grant and `S256`). payer-api implements Backend Services only, and SMART 2.2 requires `authorization_endpoint` only with the launch capabilities. | [#181](https://github.com/samarthshubham/clinic-fhir-system/issues/181) |
| DTR | Kit and guide conflict: the base Questionnaire must-support test looks for `rendering-xhtml` on `answerOption.value[x]` and for `answerOption.valueReference`. DTR 2.2.0 closes the `answerOption.value[x]` slicing to `valueCoding` and `valueReference`, and `rendering-xhtml` may only extend a `string`, so a Questionnaire that carries it fails validation. R4 allows answer options only on `choice` and `open-choice` items (`que-5`), and the validator rejects a `valueReference` answer to those items, so a form with reference options produces responses that fail validation. The four standard forms and the adaptive home oxygen form carry every other base, standard and adaptive search must-support element, and the clinic DTR client renders and saves them, including option XHTML when a form sends it (E9-S14). | [#211](https://github.com/samarthshubham/clinic-fhir-system/issues/211) |
| DTR | Clinic-api evaluates package CQL Libraries for `text/cql` and `text/cql-identifier` expressions that name a Library statement. Every item expression in the DTR forms is CQL; the forms keep `x-fhir-query` variables, which are data retrieval, not flow or rendering logic (DTR spec-18). A statement reads only resource types its Library declares in `dataRequirement` and a form query fetched, so clinic-api fetches nothing for CQL beyond the form's own queries; when that query failed, the statement is not evaluated and its item stays empty. Expressions over the answers so far (the body mass index, the reduced ejection fraction) get the QuestionnaireResponse as the Library's input parameter. Each Library carries compiled JSON ELM (`application/elm+json`, built without annotations) next to its CQL, and `DtrLibraryElmTest` fails when it differs from the compiled CQL. Each CQL expression in a Questionnaire carries the compiled ELM of its statement in the DTR `alternativeExpression` extension, checked by the same test. `DtrCqlParityTest` compares the CQL answers with the FHIRPath expressions they replaced for the seeded patients. The kit's CQL Library check, its Questionnaire expression ELM check and its check that item expressions use CQL pass (DTR kit 0.18.1). See [ADR 0005](adr/0005-prepopulation-fhirpath-first.md). | [#80](https://github.com/samarthshubham/clinic-fhir-system/issues/80) |
| DTR | The kit's `ValueSet/$expand` check is skipped. The kit calls `$expand` only for ValueSets a package returns without an expansion, and the payer's packages return them expanded. The operation is covered by the payer-api interop tests (`AdaptiveFormInteropTest`) and the [DTR Postman collection](../payer-api/integration-tests/dtr.postman_collection.json), not by the kit. | [#210](https://github.com/samarthshubham/clinic-fhir-system/issues/210) |
| PAS | Request and response Bundle references resolve and fixture `urn:uuid:` URLs are version-4 UUIDs. A registered client manages its own subscription for the pended scenario (docs/11 §3 "PAS subscriptions for registered clients"). The PAS 0.16.0 kit passes all 23 tests in the approval, denial, Subscription Setup, pended and error groups; the runner resumes the setup wait once the handshake arrives and decides the pended request as the reviewer. `Subscription/$status` and `$events` are not implemented, and the kit does not call them. | [#187](https://github.com/samarthshubham/clinic-fhir-system/issues/187) |
| PDex | The official payer suite runs the HRex member match as the `northwind-mutual` partner. The runner sets the consent period around the run date, and the golden fixture's consent runs to 2036. It also leaves `relationship` and `period` out of the `CoverageToLink` it sends: the suite tests HRex 1.0.0, which does not mark them must-support, while HRex 1.2.0 requires `relationship`, so the fixture keeps both. Two member-match checks still fail because of the kit, see [PDex 2.0.0 kit against 2.2.0](#pdex-200-kit-against-220). Bulk `Group/$multi-member-match` is not on the roadmap. | [#207](https://github.com/samarthshubham/clinic-fhir-system/issues/207), [#249](https://github.com/samarthshubham/clinic-fhir-system/issues/249) |
| PDex | Kit problem: `pdex_member_match_response_profile` validates the `$member-match` answer against HRex 1.0.0. The answer follows HRex 1.2.0, and no answer can satisfy both and still return the `MemberId`. | [#249](https://github.com/samarthshubham/clinic-fhir-system/issues/249) |
| PDex | Kit problem: `pdex_member_match_identifier_to_id` searches `Patient?identifier=` with the partner's system token and gets 403. The guides do not require that search, and the payer keeps partner tokens away from Patient reads and searches. | [#249](https://github.com/samarthshubham/clinic-fhir-system/issues/249) |
| Plan-Net | The InsurancePlan owned-by and administered-by name chains, the OrganizationAffiliation organization and network chains and the Location reverse chain through InsurancePlan coverage-area return the seeded directory, and Organization validation passes. The remaining kit failures come from how the 1.1.0 kit picks its chain values and from 1.1.0 rules that 1.2.0 changed, see [Plan-Net 1.1.0 kit against 1.2.0](#plan-net-110-kit-against-120). | [#186](https://github.com/samarthshubham/clinic-fhir-system/issues/186), [#286](https://github.com/samarthshubham/clinic-fhir-system/issues/286) |
| Formulary | `CapabilityStatement.instantiates` now declares the server canonical, so the capability group passes. The remaining differences between the 2.0.1 kit and the 2.1.0 profiles are in [Formulary 2.0.1 kit against 2.1.0](#formulary-201-kit-against-210). | [#185](https://github.com/samarthshubham/clinic-fhir-system/issues/185) |

The released PDex, Plan-Net and Drug Formulary suites test earlier versions than the project's declared versions. Keep the native validator on PDex 2.2.0, Plan-Net 1.2.0 and Drug Formulary 2.1.0. The kits reach the payer through a local HTTPS proxy with a throwaway CA, so the CRD, DTR, PDex, Plan-Net and Drug Formulary TLS tests pass against it and describe the synthetic environment only ([runbook](../infra/inferno/README.md#tls)).

The PDex Payer Server Patient group (US Core 3.1.1) passes all 11 tests, including the `_revinclude=Provenance:target` search and the must-support test, after the seed added enrollment Provenance and the member Patient must-support elements (13 Dec 2026; before: 10 passed, 1 skipped, with the reverse inclusion answering 400).

### PDex 2.0.0 kit against 2.2.0

The kit (0.13.3) tests PDex 2.0.0 with HRex 1.0.0. The payer follows PDex 2.2.0 with HRex 1.2.0. In the `$member-match` group:

| Check | Cause | Outcome |
|---|---|---|
| `pdex_coverage_to_link_minimal_validation` (optional) | Runner. It inspects the request, not the payer, and rejects `relationship` and `period` in `CoverageToLink`. HRex 1.0.0 marks neither must-support. HRex 1.2.0 makes `relationship` mandatory and both must-support. | The runner removes both elements from the request it gives the kit. The fixture stays valid against 1.2.0. |
| `pdex_member_match_response_profile` | Kit. The HRex 1.0.0 response profile allows only the `MemberIdentifier` parameter, typed `v2-0203#MB`. HRex 1.2.0 types it `hrex-temp#UMB` and adds the optional `MemberId`, which PDex 2.2.0 says the payer SHOULD return. | Fails. The answer matches the golden `pdex/member-match-out.json`, which ig-validate checks against 1.2.0. |
| `pdex_member_match_identifier_to_id` | Kit. It searches for the Patient id because the 1.0.0 answer has no `MemberId`. The requirement it cites ([PDex 2.0.0](https://hl7.org/fhir/us/davinci-pdex/STU2/payertopayerexchange.html#the-member-match-operation)) asks for the id in the `$member-match` answer, not for a search. PDex 2.2.0 returns the id there and gives data access through a member-scoped token. | Fails with 403. `PayerToPayerInteropTest` checks that a partner token cannot read or search Patients, even after a match. |

### Plan-Net 1.1.0 kit against 1.2.0

The kit (0.13.4) tests Plan-Net 1.1.0. The payer validates and publishes 1.2.0. The seed adds the relationships and Must Support examples the kit looks for: telecom with available times and an intermediary, accepting-patients and qualification extensions, hours, holidays, identifiers with types, geolocation and a GeoJSON state boundary. A parent Organization (Praxis Health Group) with `partOf` from the health plan, the clinic and the network, and a clinic-managed campus Location above the practice location, give the `partof` chains their values. The Network is `partOf` the group rather than the health plan because the kit takes one `partof` value from the first Organization with `partOf` and HAPI follows one level, so a Network under the health plan would break `OrganizationAffiliation?network.partof`. The clinic and the Network name the directory Endpoint, and the Endpoint names the clinic as its managing organization. Neither can be written first into an empty payer HAPI, so the seed loads the directory as one transaction. The parent group, health plan, network and issuer Organizations carry `address.text`. Praxis Clinic does not: the kit takes its one address chain value from the clinic, and with the clinic's full address the chains to the other Organizations (`partof.address`, `network.address`, `primary-organization.address`) match nothing. FHIR R4 lets the `address` parameter match it, but the payer HAPI indexes only the address parts, so the seed first replaces the `Organization-address` SearchParameter with one that also indexes the text. Qualification issuers are directory Organizations of type `bus`: a fictional medical licensing board and internal medicine board. The suite now reports 234 passed, 9 failed and 10 skipped (it was 232, 9 and 12):

| Group | Passed | Not passed |
|---|---|---|
| Capability statement | 5 | none |
| Endpoint | 13 | none |
| InsurancePlan | 19 | 2 forward chains |
| OrganizationAffiliation | 38 | 3 forward chains |
| PractitionerRole | 38 | 2 forward chains; Must Support skip for the qualification sub-extensions |
| Practitioner | 15 | none |
| HealthcareService | 31 | 2 skips from the kit's earlier-results rule |
| Location | 30 | 1 skip from the kit's earlier-results rule |
| Network | 20 | 1 forward chain; Must Support skip for `telecom` |
| Organization | 25 | 1 forward chain; 5 skips from the kit's earlier-results rule |

Why the rest does not pass:

| Kit behaviour or 1.2.0 change | Effect on the payer |
|---|---|
| Each forward-chain test takes its value from the first resource of the target type that any earlier group returned, whatever it references. The Praxis Clinic Organization comes first, so the kit searches `InsurancePlan?owned-by.name=Praxis Clinic` or `PractitionerRole?network.type=prvgrp`. | 9 chains: InsurancePlan `owned-by.name` and `administered-by.name`; OrganizationAffiliation `primary-organization.name`, `primary-organization.type` and `network.name`; PractitionerRole `network.name` and `network.type`; Organization and Network `partof.name`. Each returns results with a value the directory holds. The seed checks the name chains on InsurancePlan and OrganizationAffiliation (`payer-directory.feature`), and `PlanNetDirectoryInteropTest` covers the forwarding. |
| Reverse-chain and `_revinclude` tests only look at OrganizationAffiliation resources gathered earlier in the same group. | The seeded affiliation carries location, network, service, specialty and both organizations, but the Organization, Location and HealthcareService groups never gather it. |
| 1.2.0 sets `plannet-Network` `telecom` to 0..0; 1.1.0 lists it as Must Support. | The Network has a contact with a phone number instead, and the payer HAPI rejects a Network telecom. |
| 1.2.0 slices the qualification sub-extensions directly under `PractitionerRole.extension`; the 1.1.0 kit expects them inside `extension:qualification`. | The seeded role carries the complete qualification extension. |

### Formulary 2.0.1 kit against 2.1.0

The kit (0.13.3) tests Drug Formulary 2.0.1. The payer validates and publishes 2.1.0, and the pins stay unchanged. The first run found `CapabilityStatement.instantiates` missing, one PayerInsurancePlan without drug coverage and one FormularyItem tier code unknown to 2.0.1. After the fixes below, the six automated groups report:

| Group | Passed | Not passed |
|---|---|---|
| Capability statement | 6 | none |
| PayerInsurancePlan | 15 | none |
| Formulary | 10 | 3 skipped: the kit finds no `coverage-type`, `formulary-coverage` or `coverage-area` values on the Formulary resources to search with |
| FormularyItem (Basic) | 14 | `validation_test`: the drug tier `non-preferred`, see below |
| FormularyDrug (MedicationKnowledge) | 9 | none |
| Location | 7 | 2 skipped: no `address-city` or `address-postalcode` values on the Location examples |

Differences between the 2.0.1 kit and the 2.1.0 profiles, from the package differentials:

| Profile | Difference in 2.1.0 | Effect on the payer |
|---|---|---|
| CapabilityStatement | The version stays 2.0.1, with the same supported profiles and search parameters | `instantiates` uses the unversioned `usdf-server` canonical, which the kit and the guide's conformance expectations accept. The kit's instantiate test passes. |
| PayerInsurancePlan | `plan:drug-plan.identifier` becomes Must Support, and `cost:coinsurance.value` and `cost:copay.value` have a minimum of 1 | The seeded Gold PPO drug plan carries an identifier, a copay and a coinsurance cost. |
| PayerInsurancePlan examples | The kit validates every InsurancePlan the search returns as a PayerInsurancePlan, so Silver HMO failed on the required `drug-coverage` and `drug-plan` slices | Silver HMO now declares the profile, a drug plan and a drug coverage that references the published formulary. Gold PPO also gains the pharmacy and formulary contacts and a specialty tier coinsurance cost. |
| DrugTierCS | 2.1.0 adds `preferred` and `non-preferred`; 2.0.1 has neither | Seeded FormularyItems use `non-preferred`, which is valid in 2.1.0, so the 2.0.1 kit reports one FormularyItem as invalid. No product change. |
| Formulary, FormularyDrug | No differential change | Kit results apply as they are. |
| InsurancePlanLocation | `address` is no longer Must Support and `meta.lastUpdated` is dropped from the differential | The Location results are unaffected. |
