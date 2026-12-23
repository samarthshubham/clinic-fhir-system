# Payer architecture

How the payer side (a fictional health plan, **Praxis Health Plan**) sits next to the existing clinic, and how the two talk through the Da Vinci IGs. For the goal and backlog, see the [roadmap](roadmap/payer-davinci.md). Decisions and their trade-offs are in [`docs/adr/`](adr/).

## 1. The two sides

![Payer and provider architecture](diagrams/payer-architecture.png)

| Layer      | Provider side (exists)                                                               | Payer side (new)                                                                                              |
| ---------- | ------------------------------------------------------------------------------------ | ------------------------------------------------------------------------------------------------------------- |
| UI         | clinician-app, patient-app                                                           | payer-app: utilization management (UM) reviewer                                                               |
| API        | clinic-api :9090: JSON for its apps, and the **client** of the payer's Da Vinci APIs | payer-api :9095: `/fhir` interop **server**, `/cds-services` (CRD), `/oauth/token`, `/api` JSON for payer-app |
| FHIR store | provider HAPI :8080 (database `hapi`)                                                | payer HAPI :8081 (database `hapi_payer`, IG packages loaded)                                                  |
| Storage    | one PostgreSQL 15 container                                                          |                                                                                                               |

The two sides share nothing but HTTP. A patient in the clinic and a member at the payer are different FHIR resources in different servers, linked by the member id on `Coverage`. This mirrors real life and is why Payer-to-Payer needs `$member-match` ([ADR 0001](adr/0001-separate-payer-service.md)).

## 2. Who calls whom

| From → to               | Call                                                                        | IG                  |
| ----------------------- | --------------------------------------------------------------------------- | ------------------- |
| clinic-api → payer-api  | `POST /cds-services/{hook}` on order sign and appointment book              | CRD                 |
| clinic-api → payer-api  | `Questionnaire/$questionnaire-package`                                      | DTR                 |
| clinic-api → payer-api  | `Claim/$submit`, `Claim/$inquire`                                           | PAS                 |
| payer HAPI → clinic-api | rest-hook on `ClaimResponse` change (shared secret)                         | PAS notification    |
| payer-api → clinic-api  | `POST /fhir/Task` (attachment request)                                      | CDex                |
| clinic-api → payer-api  | `Claim/$submit-attachment`                                                  | CDex                |
| clinic-api → payer-api  | Patient Access reads (member token), `Group/{id}/$export` (Provider Access) | PDex, ATR           |
| other payer → payer-api | `Patient/$member-match`, then a member-scoped `$export`                     | PDex, HRex          |
| anyone → payer-api      | Plan-Net and Formulary search, no auth                                      | Plan-Net, Formulary |

### Prior auth sequence

![Prior auth sequence](diagrams/prior-auth-sequence.png)

### PDex flows

The Patient Access API serves member-scoped R4 reads and searches at `/fhir/{type}` for Patient, Coverage, Encounter, Condition, Observation, MedicationDispense and ExplanationOfBenefit. A search without a patient parameter uses the authenticated member. The server applies that same compartment to subsequent pages and records each access as an AuditEvent.

ExplanationOfBenefit includes CARIN claims and PDex prior authorizations. Select prior authorizations with the standard `_profile=http://hl7.org/fhir/us/davinci-pdex/StructureDefinition/pdex-priorauthorization` filter. The public CapabilityStatement lists supported profiles and search parameters for each type. The supported grants and scopes are published at `/fhir/.well-known/smart-configuration`. [PDex 2.2 prior authorization profile](https://hl7.org/fhir/us/davinci-pdex/STU2.2/StructureDefinition-pdex-priorauthorization.html)

My insurance reads `GET /api/patients/{id}/insurance` from clinic-api. The endpoint requires patient self-access. clinic-api exchanges for a member token using the chart's payer link, then searches Coverage and ExplanationOfBenefit at payer-api. The JSON summary includes current or most recent coverage, claims, and prior authorization decisions from the PDex review action codes. Historical claims remain available when coverage ends. See [member authentication](15-payer-auth.md#4-members-patientrs-and-the-patient-claim).

![PDex flows](diagrams/pdex-flows.png)

## 3. Inside payer-api

```
payer-api/src/main/java/.../payer/
  interop/     HAPI RestfulServer + resource/operation providers: FHIR in, FHIR out; ScopeInterceptor
  cdshooks/    CRD discovery and hook handlers (CDS Hooks JSON with FHIR resources inside)
  controller/  JSON endpoints for payer-app (DTOs only)
  service/     business logic: CoverageRuleService, Adjudicator, SlaClock, MemberService, …
  mapper/      FHIR ↔ DTO
  dto/         Java records
  security/    staff roles and permissions, SMART scope parsing (see 15-payer-auth.md)
  config/      FhirConfig (payer HAPI client), RestfulServerConfig, SecurityConfig
```

Rules enforced by ArchUnit ([ADR 0002](adr/0002-fhir-at-the-payer-boundary.md)):

- `org.hl7.fhir.*` types are allowed in `interop`, `cdshooks`, `mapper` and `service`, and never in `controller` or `dto`.
- Data access goes through the payer HAPI via the shared `IGenericClient`. Nothing talks to Postgres directly.

clinic-api gets two additions:

- A `client` package with `CrdClient`, `DtrClient`, `PasClient`, `CdexClient` and `PdexClient`, each calling payer-api. Calls are wrapped by services, and controllers still see DTOs only.
  - `CrdClient` (built): `ServiceRequestService` and `AppointmentService` call it through `CrdService` before saving, with the draft resource, the patient's active Coverage and a filled prefetch, but only when that Coverage's payor identifier is `clinic.payer.payer-id` (no patient data goes to a payer the patient is not covered by). `PayerTokenClient` gets a `client_credentials` token from payer-api `/oauth/token` (`clinic.payer.client-id` / `client-secret`, scope `system/Coverage.r system/Questionnaire.r`) and caches it until 10 s before `expires_in`; a 401 from a hook evicts it. Both use one `RestClient` with a 2 s connect and read timeout (`clinic.payer.timeout`). Any failure fails open with a "Coverage unknown" card, and the log line has the hook, hook instance and resource ids only.
  - `DtrClient` (built): `DtrService` posts the saved order and the patient's active Coverage with this payer to `$questionnaire-package` (DTR input profile, CRD Coverage and ServiceRequest profiles, clinic-only extensions removed) and uses the first `packagebundle`. Documentation cannot be built without the Questionnaire, so a timeout, error or bad answer is not failed open: the `/api/service-requests/{id}/documentation` endpoints answer 503. The response is stored in the provider HAPI as a `dtr-questionnaireresponse` linked to the order by `qr-context` (the profile forbids `basedOn`) and to the Coverage by `qr-coverage` ([03-fhir-mapping.md](03-fhir-mapping.md#questionnaireresponse-dtr-documentation)); PAS (E4-S1) finds it the same way.
- An `interop` package with one inbound FHIR endpoint, `POST /fhir/Task`, for CDex attachment requests, authenticated with a payer system token.

### JSON endpoints for payer-app

Staff bearer token from `POST /api/auth/login` ([15-payer-auth.md](15-payer-auth.md)). Errors are `{ "status", "message" }`: 404 for an unknown member, 503 when the payer HAPI is down, 502 when it answers with an error (its diagnostics are not passed on).

| Method | Path                           | Permission    | Returns                                                            |
| ------ | ------------------------------ | ------------- | ------------------------------------------------------------------ |
| `GET`  | `/api/members?name=&memberId=` | `member:read` | `PageResponse<MemberSummary>`: `{items, total}`, up to 100 members |
| `GET`  | `/api/members/{id}`            | `member:read` | `MemberResponse`                                                   |

How `MemberService` reads the payer HAPI:

| DTO field                                        | Payer HAPI query / FHIR path                                                                                                                                                                                                                                                                                                                                                                                                                                                              |
| ------------------------------------------------ | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| search                                           | `Patient?identifier=http://praxishealthplan.example/fhir/identifier/member-id\|{memberId}` (system only when `memberId` is blank, so only members match), `&name={name}`, `&_revinclude=Coverage:beneficiary`                                                                                                                                                                                                                                                                             |
| `id`                                             | `Patient.id`, the path variable of the detail endpoint                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| `memberId`                                       | `Patient.identifier[system=…/member-id].value`; a Patient without one is not a member (404)                                                                                                                                                                                                                                                                                                                                                                                               |
| `firstName`, `lastName`, `dateOfBirth`, `gender` | `Patient.name[0].given`, `.family`, `Patient.birthDate`, `Patient.gender`                                                                                                                                                                                                                                                                                                                                                                                                                 |
| `planName`, `coverageStatus` (search)            | the current Coverage: the newest `active` one, else the newest by `period.start`; `Coverage.class[type=plan].name`, `Coverage.status`                                                                                                                                                                                                                                                                                                                                                     |
| `coverages[]` (detail)                           | `Coverage?beneficiary=Patient/{id}`, newest first: `status`, `period`, `payor[0].display`, `relationship`                                                                                                                                                                                                                                                                                                                                                                                 |
| `coverages[].plan`                               | `InsurancePlan?identifier=…/insurance-plan\|{Coverage.class[type=plan].value}`: `id`, `name`, `plan[0].type.text`; falls back to the Coverage class when the plan is missing                                                                                                                                                                                                                                                                                                              |
| `priorAuths[]` (detail)                          | `Claim?patient=Patient/{id}&use=preauthorization&_revinclude=ClaimResponse:request&_sort=-created`: `Claim.status`, `created`, `item[0].productOrService`, and `ClaimResponse.outcome` / `preAuthRef`. `decision` is read from the current ClaimResponse review actions (X12 306 `A4` pended, `A3` denied, `A1` approved, otherwise null) because `outcome` only says processing completed. `serviceCode` and `serviceCodeSystem` come from the item coding. `Claim/$submit` stores them. |

payer-app shows the search at `/members` (a sortable, paged `mat-table`) and the detail at `/members/:id`.

### CDS Hooks for CRD

The `cdshooks` package serves [CRD 2.2.1](https://hl7.org/fhir/us/davinci-crd/STU2.2/) over CDS Hooks. Bodies are CDS Hooks JSON with FHIR R4 resources inside; errors are an `OperationOutcome` with the HTTP status.

| Method | Path                                 | Auth                                                               | Returns                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| ------ | ------------------------------------ | ------------------------------------------------------------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `GET`  | `/cds-services`                      | public                                                             | discovery: `order-sign-crd`, `order-select-crd`, `appointment-book-crd`, `encounter-start-crd` and `order-dispatch-crd`, each with `davinci-crd.version: ["2.2"]`, one `davinci-crd.configuration-options` entry (`coverage-info`, boolean, default `true`) and the prefetch templates below. A request with `extension."davinci-crd.configuration"."coverage-info": false` gets empty `cards` and no `systemActions` (CDS Hooks omits an empty array); unknown configuration keys are ignored |
| `POST` | `/cds-services/order-sign-crd`       | system token with `system/Coverage.r`, or a trusted CDS client JWT | cards + `systemActions`                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| `POST` | `/cds-services/order-select-crd`     | same                                                               | same, without documentation                                                                                                                                                                                                                                                                                                                                                                                                                                                                    |
| `POST` | `/cds-services/appointment-book-crd` | same                                                               | same as order-sign, for each `Appointment` in `context.appointments` (code: `serviceType[0]`)                                                                                                                                                                                                                                                                                                                                                                                                  |
| `POST` | `/cds-services/encounter-start-crd`  | same                                                               | same as order-select (a CRD secondary hook, so no documentation), for the `encounter` prefetch, which must be `context.encounterId` (code: `type[0]`)                                                                                                                                                                                                                                                                                                                                          |
| `POST` | `/cds-services/order-dispatch-crd`   | same                                                               | same as order-sign, for the `ServiceRequest`s in the `dispatchedOrders` prefetch named in `context.dispatchedOrders`; the card names the performer (`context.performer`, else the `owner` of the order's Task in `context.fulfillmentTasks`). Each fulfillment Task's `focus` must be a dispatched order, and performer and owner must be references, else 400                                                                                                                                 |

| Prefetch key       | Template                                                                                  |
| ------------------ | ----------------------------------------------------------------------------------------- |
| `patient`          | `Patient/{{context.patientId}}`                                                           |
| `coverage`         | `Coverage?patient={{context.patientId}}&status=active`                                    |
| `practitioner`     | `{{context.userId}}` (not on order-dispatch, which has no `userId`)                       |
| `encounter`        | `Encounter/{{context.encounterId}}` (encounter-start only)                                |
| `dispatchedOrders` | `ServiceRequest?_id={{context.dispatchedOrders.ServiceRequest.id}}` (order-dispatch only) |

How a hook is answered:

1. The request needs `hook` (matching the service), `hookInstance`, `context.patientId` and a `context.draftOrders` Bundle; order-select also needs `context.selections` and answers only for the selected orders. Draft orders other than `ServiceRequest` are ignored for now.
2. The `coverage` prefetch must hold exactly one Coverage. When it is missing, payer-api runs the template against the hook's `fhirServer` with `fhirAuthorization.access_token`, but only for servers on `payer.crd.prefetch-fhir-servers` (empty by default, so hooks can't make payer-api call any URL). Otherwise the answer is 412.
3. The Coverage must name Praxis Health Plan when its `payor` carries an identifier (`payer.crd.payer-identifiers`), else 400. Its member id (`identifier[system=…/member-id]`, else `subscriberId`) is looked up in the payer HAPI (`Coverage?identifier=…`). The member is verified when one of their Coverages is `active` and its period covers today.
4. Each order's code goes to `CoverageRuleService` (§6) with the order's `priority`.

Each order, appointment or encounter gets a `systemActions` entry of type `update`: the resource with the `ext-coverage-information` extension added. The card detail names what it is about ("this order", "this appointment", "this encounter", "this order at Organization/…").

| Case                                                              | `covered`     | `pa-needed`   | Also                                                         | Card                                              |
| ----------------------------------------------------------------- | ------------- | ------------- | ------------------------------------------------------------ | ------------------------------------------------- |
| no PA (or waived for `stat`)                                      | `covered`     | `no-auth`     |                                                              | info, "Covered, no prior authorization needed: …" |
| PA, no documentation                                              | `covered`     | `auth-needed` |                                                              | warning, "Prior authorization needed: …"          |
| PA + documentation (order-sign, appointment-book, order-dispatch) | `covered`     | `auth-needed` | `doc-needed=clinical`, `reason`, `questionnaire`             | warning, "Prior authorization needed: …"          |
| member not found / no active coverage                             | `not-covered` |               | `reason` = CRD `temp#no-member-found` / `no-active-coverage` | warning, "Coverage could not be verified"         |

Every extension also has `coverage` (the client's Coverage), `date` and a `coverage-assertion-id`. Card and assertion ids are UUIDs derived from `hookInstance` and the order, so a retried hook gets the same ids.

- `doc-purpose` is left out. `withpa` is the right code, but CRD 2.2.1's invariant `crd-ci-q4` evaluates to empty, so it fails, whenever `pa-needed` is `auth-needed` and `doc-purpose` is `withpa`; the HL7 validator rejects every such extension. `doc-purpose` is optional, and the questionnaire still says which form to fill.
- CRD says coverage information SHALL travel in the `systemAction` and not as a card. We also send one Instructions card per order (topic `cdshooks-card-type#coverage-info`), because the clinician order dialog (E2-S4) shows its text. This is a deliberate deviation.
- 400 for a malformed request, no or several Coverages, or another payer; 404 for an unknown service; 412 for a missing prefetch that can't be fetched; 401/403 for a missing token, a token without `system/Coverage.r` (member tokens never qualify) or an invalid CDS client JWT ([15-payer-auth.md](15-payer-auth.md#cds-hooks)); 502/503 when the payer HAPI fails.
- Every hook call, including failed ones, records the `crd.hook` timer (tags `service`, `status`; Prometheus `crd_hook_seconds`) and writes an `AuditEvent` to the payer HAPI in the background: client id, `hookInstance`, HTTP outcome and the payer Coverage, no PHI.

### PAS request assembly in clinic-api

`PasRequestService.build(orderId, billing)` reads the saved order, the patient's active Coverage with Praxis Health Plan, the ordering Practitioner and both Organizations. The ordering Practitioner needs an NPI. The submitting clinic also needs an NPI so it can use the same identity in PAS inquiry. The request includes the completed DTR QuestionnaireResponse for the same patient, order, Coverage and Questionnaire when CRD requested documentation. The DTR response is projected to the US Core QuestionnaireResponse profile for PAS and keeps the answers and their authorship. A missing NPI or incomplete required documentation maps to a JSON 400.

The Claim uses `preauthorization` and a stable `http://praxis.clinic/fhir/identifier/claim|PX-PA-<order-id>` for replay. Routine orders use normal Claim priority. Urgent, ASAP and stat orders use stat Claim priority and retain the original priority on the bundled ServiceRequest. The PAS PractitionerRole uses a work contact from the submitting clinic or ordering Practitioner, to meet the US Core PractitionerRole contact requirement. The billing input supplies the place of service, service category and any diagnosis codes. Orders already coded for PAS supply their own service code. A clinically coded order needs its corresponding billing code. Praxis demo Coverages identify the patient as the subscriber. [US Core PractitionerRole](https://hl7.org/fhir/us/core/STU7/StructureDefinition-us-core-practitionerrole.html)

Decision: keep the CRD assertion, including its id, on the PAS ServiceRequest because the PAS ServiceRequest profile defines the coverage slice there. Source resources use their provider FHIR URL, and synthesized resources use a UUID URN. The builder resolves references within the submitted bundle. [PAS ServiceRequest](https://hl7.org/fhir/us/davinci-pas/2.2.1/en/StructureDefinition-profile-servicerequest.html), [PAS submission rules](https://hl7.org/fhir/us/davinci-pas/en/specification.html#prior-authorization-submission)

### PAS: `Claim/$submit`

`POST /fhir/Claim/$submit` ([PAS 2.2.1](https://hl7.org/fhir/us/davinci-pas/STU2.2/), `ClaimSubmitProvider` → `ClaimSubmitService`) takes a PAS request bundle, as the `resource` parameter of a `Parameters` or as the raw body, and answers with a PAS response bundle. It needs a system token with `system/Claim.c`; member tokens get 403 (the response nests other resources, so the operation is `systemOnly`).

1. **Shape.** Exactly one Claim with `use=preauthorization`, an identifier with system and value, items, and a focal insurance whose Coverage is in the bundle. Otherwise 400.
2. **Validation.** The bundle goes to the payer HAPI's `Bundle/$validate` with `…/profile-pas-request-bundle` explicitly set on the validation copy's `meta.profile`. HAPI 8.12 can report URL discriminator processing errors while first evaluating the official CRD 2.2.1 coverage-information snapshot. If those are the only errors, the payer repeats the same read-only validation once. Remaining `error` or `fatal` issues give a 422 with an `OperationOutcome` of just those issues, and nothing is stored.
3. **Idempotency (NFR-REL-1).** `Claim?identifier={system}|{value}&_revinclude=ClaimResponse:request`. If the Claim is already there, the first `ClaimResponse` is returned again and nothing new is written.
4. **Adjudication.** The member id from the Coverage (`…/member-id` identifier, else `subscriberId`) goes through `MemberCoverageService`. Then `PriorAuthAdjudicator` applies the `coverage-rules.yaml` rule for each item's `productOrService` (the first coding with a rule) to the answers of every QuestionnaireResponse in the bundle, as in §6. The order priority for `emergencyExempt` comes from the item's `extension-requestedService` order. A member who is not found or has no active coverage is denied with reason `no-member-found` / `no-active-coverage`.
5. **Storage.** One transaction on the payer HAPI: each QuestionnaireResponse, the Claim (conditional create on its identifier) and the ClaimResponse. The patient, the focal Coverage and the insurer are re-pointed at the payer's member `Patient`, `Coverage` and payor `Organization`. Other provider resources stay references to the provider's server (their `fullUrl`), or to their identifier when the bundle only gave a `urn:uuid`.
6. **Deadline (NFR-REG-1).** `SlaClock` (injected `Clock`) sets the Claim extension `http://praxishealthplan.example/fhir/StructureDefinition/decision-deadline`: 72 h when `Claim.priority` is `stat` (expedited), else 7 days. The clock runs from `Claim.created`, or from now when `created` is missing or in the future, so a backdated submission (Tony Stark, §5 of the roadmap) can be breached.
7. **Response.** `ClaimResponse` (PAS profile): `outcome=complete`, a `disposition`, and `preAuthRef` plus an identifier `…/identifier/prior-auth|PHP-PA-XXXXXXXX`, derived from the Claim identifier. Each item's adjudication has the PAS `reviewAction` with X12 306 `A1` approved (with `number` = preAuthRef), `A3` denied, `A4` pended or `NA` no PA needed. A denial also has `adjudication.reason`, a code from `…/CodeSystem/denial-reason` plus the text (NFR-REG-2). The wire copy uses the submitter's references (patient, insurer, requestor = `Claim.provider`, request = the submitted Claim); a reference to an entry of the request Bundle is returned as that entry's `fullUrl`, so the references resolve inside the response Bundle. Generated `urn:uuid:` URLs are version-4 UUIDs, as the Inferno PAS kit requires. The bundle also carries the patient and both Organizations from the request.
8. **Audit (NFR-AUD-1).** Every call, including failed ones, writes an `AuditEvent` named `Claim/$submit` in the background: client id, the Claim identifier value, the HTTP outcome and the stored Claim and ClaimResponse ids.

Terminology: the payer HAPI has no CPT, HCPCS, ICD-10-CM or X12 code systems, and PAS binds claim lines (`X12278RequestedServiceType`), diagnoses and the attachment report type as required. `terminology/codesystems/` holds a `fragment` CodeSystem for each, with only the demo codes. The Plan-Net specialty bindings use the NUCC provider taxonomy, which also gets a fragment (`nucc-provider-taxonomy.json`). `payer-terminology.feature` seeds them. A CodeableConcept in a required-bound element must use one code system: HAPI rejects a SNOMED + CPT pair even though the CPT code is in the value set. PAS claim lines carry one CPT, HCPCS or X12 code, and `coverage-rules.yaml` lists the corresponding PAS codes for the clinical orders (§6).

The clinic sets `Claim.item.productOrService.text` to the order's display text beside the single code, so the queue, review claim lines, member history and My insurance show the service name. Claims stored without text fall back to the code.

The emergency cardiac workup has a clinical SNOMED code in the chart and no procedure billing code. PAS binds both the claim line and the linked order to the requested service type value set. Both use the X12 service classification `1365#86` for emergency services. The shared rules use the order priority to apply the emergency exemption. [PAS requested service value set](https://hl7.org/fhir/us/davinci-pas/STU2.2/ValueSet-X12278RequestedServiceType.html), [X12 service type codes](https://x12.org/codes/service-type-codes).

### PAS: `Claim/$inquire`

`POST /fhir/Claim/$inquire` uses a system token with `system/Claim.r`. It accepts a PAS Inquiry Request Bundle directly or as the `resource` parameter of a `Parameters`. The payer HAPI validates the bundle before any lookup.

Decision: `Claim.identifier` carries the inquiry trace. Use `Claim.related.reference` for the original Claim's identifier system and value or supply the payer's authorization number as a PAS authorization reference. The request includes the patient with the Praxis member identifier and the submitting provider with its NPI. Matching also checks the provider reference stored at submission. A request without a matching Claim and decision returns empty `Parameters`. [PAS 2.2.1 Prior Authorization Inquiries](https://hl7.org/fhir/us/davinci-pas/2.2.1/en/specification.html#prior-authorization-inquiries), [FHIR R4 Claim.related.reference](https://hl7.org/fhir/R4/claim-definitions.html#Claim.related.reference)

Each `return` parameter is a PAS Inquiry Response Bundle. Its first entry is the current ClaimResponse, chosen by decision creation time with last-update time as the tiebreaker. The wire response uses the patient, insurer and provider references from the inquiry. The inquiry records an AuditEvent and leaves the prior authorization state untouched.

### Utilization management queue

`GET /api/prior-auths?status=pended` requires `priorauth:read` and returns `{items, total}`. Each row includes the payer Claim id, authorization reference, member and service labels, expedited status, deadline, signed seconds remaining and breach flag. The queue uses the latest matching PAS ClaimResponse and its X12 review actions. Publishing the decision in a PDex prior authorization ExplanationOfBenefit requires the X12 306 review-action binding. PDex uses the HTTPS HCPCS canonical. A PAS service classification that supplies no procedure code appears as the PDex procedure value set’s `not-applicable` code with the original service label. The demo seeds a limited expansion for the four supported decisions from the published PAS ClaimResponse examples and the Utah Medicaid 278 companion guide (page 42). [PAS examples](https://hl7.org/fhir/us/davinci-pas/2.2.1/en/artifacts.html), [Utah Medicaid 278 companion guide](https://medicaid.utah.gov/Documents/pdfs/hipaa/PA-Health%20Care%20Services%20Request%20for%20Review%20and%20Response%20Companion%20Guide%20%28278%29.pdf#page=42). A final decision removes the request from the queue. The UI sorts pended requests by deadline, oldest first, and can filter to expedited ones. `status=decided` lists approved and denied requests newest decision first, with `outcome` and `decidedAt` (the current ClaimResponse `created`). `providerName` is `Claim.provider.display`, which `Claim/$submit` fills from the submitted requestor Organization or Practitioner; requests stored without it show no provider.

Decision for NFR-REG-1. The queue uses the deadline saved at submission, or applies the same `SlaClock` to older claims without a saved deadline. It flags a breach after the deadline passes and keeps overdue requests visible for review. [CMS-0057-F decision timeframes](https://www.cms.gov/newsroom/fact-sheets/cms-interoperability-prior-authorization-final-rule-cms-0057-f)

### Prior authorization review

`GET /api/prior-auths/{claimId}` requires `priorauth:read`. The queue links to a review page with claim lines, the matching coverage rule and criteria, questionnaire answers and attachment metadata. PAS submissions store referenced DocumentReferences and QuestionnaireResponses in the payer HAPI. The review follows local references for the same member and sends no external attachment URLs to the browser. It also returns the member (from the payer Patient and Coverage, null when the Patient is not on file), the decision deadline and whether it was missed. `GET /api/prior-auths/{claimId}/attachments/{index}` serves content the payer holds, under the same checks; only PDF, plain text, PNG and JPEG keep their content type, and everything is sent as a download.

`POST /api/prior-auths/{claimId}/decision` requires `priorauth:decide`, granted only to `UM_REVIEWER`. The request carries `decision` (`APPROVE`, `DENY`, or `PEND`). Denial requires `reasonCode` and `reasonText`. The request changes the pending PAS review actions and preserves the authorization reference and previous final line decisions. Tony Stark's overdue request from the demo seed opens directly from the review queue.

The payer writes the new ClaimResponse version and reviewer Provenance in one FHIR transaction. The version precondition protects the update from a concurrent change. HAPI resolves the Provenance target to the stored ClaimResponse version. `$inquire` reads the latest version and a repeated `$submit` returns the original version. [FHIR version-aware updates](https://hl7.org/fhir/R4/http.html#concurrency), [FHIR Provenance](https://hl7.org/fhir/R4/provenance.html)

### Prior authorization metrics

`GET /api/metrics/prior-auth?period=30d` requires `priorauth:read`. The supported periods are the last 7, 30 (default) or 90 days, measured from `Claim.created`, which is the submission time used by the SLA clock. The report counts each active preauthorization once using the latest matching response, provided it is active. Pending lines keep a request pended. A completed response with a denied line counts as denied, and complete or partial certifications count as approved when no line is denied or pended. Requests that did not require authorization are excluded. Median decision time measures elapsed seconds from submission to the final response and is null when there are no final decisions with valid timing. [CMS prior authorization metrics guidance](https://www.cms.gov/initiatives/burden-reduction/overview/interoperability/frequently-asked-questions/improving-prior-authorization-processes)

The Metrics page and `payer_prior_auth_requests{period,outcome}` and `payer_prior_auth_median_decision_seconds{period}` use the same HAPI snapshot, refreshed on demand after 10 seconds. The period counts are Prometheus gauges because decisions and the passage of time can lower them. Divide an outcome count by the sum of the counts for the selected period to reproduce the percentage when the denominator is positive. `payer_prior_auth_decisions_total{outcome}` counts successful submit and reviewer decision events from process start. A pended request that becomes approved contributes one event to both counter series. Its current period count moves from pended to approved. Replayed submissions and failed writes do not increment the counters. [Prometheus metric types](https://prometheus.io/docs/concepts/metric_types/)

The Payer row in Grafana's `clinic-api` dashboard shows mean CRD hook latency by service, current PA outcomes for the last 30 days, and median time to a final decision for that period. The `payer_prior_auth_overdue` gauge counts open pended requests past their decision deadline, including requests outside the reporting periods. The Grafana rule evaluates the gauge each minute and fires when the count is positive. An unavailable gauge puts the rule in No Data.

### PAS subscriptions for registered clients

A client registered under `payer.pas-subscriptions.clients` (dev: `kestrel-pas-client`, scopes `system/Claim.c system/Claim.r system/Subscription.crud`) manages its own R4 `Subscription` resources at `/fhir/Subscription` (`PasSubscriptionProvider` → `PasSubscriptionService`). The service accepts the PAS topic, the `rest-hook` channel and `full-resource` content only, as the R4 backport of the topic-based model requires ([Subscriptions R5 Backport 1.1.0](https://hl7.org/fhir/uv/subscriptions-backport/STU1.1/), [PAS subscription requirements](https://hl7.org/fhir/us/davinci-pas/2.2.1/en/specification.html#subscription)).

- **Filter.** `criteria` carries one `backport-filter-criteria` extension, `org-identifier=<system>|<value>`. It must equal the organization identifier registered for the client, so a client cannot subscribe to another organization's decisions (403). A client reads, updates and deletes only its own subscriptions; another client's id answers 404. At most 20 subscriptions per client.
- **Lifecycle.** A create answers `requested`. After the 201 the payer posts a backport handshake notification to the endpoint, retrying at 1, 2, 4, 8 and 16 seconds, and the status becomes `active` or `error`. A later update to `off` stops notifications.
- **Endpoint safety.** `channel.endpoint` must sit under an `endpoint-prefixes` entry registered for the client: http(s) only, no userinfo, fragment or `..` segment. Delivery never follows redirects and sends only the registered plain headers (at most five, no Host, Content-Type or hop-by-hop headers). No client is registered outside the dev profile, so production sends nothing.
- **Notification.** A pended PAS response is kept as a tagged `Binary` in the payer HAPI (the payer HAPI rejects topic-based subscription criteria, so subscriptions are stored there as `Binary` too). When a reviewer approves or denies the request (`PriorAuthReviewService`), each active subscription of the submitting client whose filter matches the Claim's provider organization gets a history Bundle: the backport status Parameters entry (`event-notification`) followed by the updated PAS response Bundle as the focus. A pend decision sends nothing, and a delivery failure never fails the decision.
- **Not implemented.** `Subscription/$status` and `$events`; clients use the notification. Decision: the R4 backport profile of the notification is used because the payer serves FHIR R4.

### Clinic decision notifications

The payer API registers one named R4 rest-hook in the payer HAPI for `ClaimResponse?use=preauthorization`. The hook sends an empty POST with `X-PAS-Decision-Secret` to `/api/alerts/prior-auth-subscription`. Configure `PAS_DECISION_WEBHOOK_SECRET` on both applications and `PAS_DECISION_WEBHOOK_URL` on payer-api. Use HTTPS outside local development. The clinic compares the shared secret in constant time and derives all patient and decision data from authenticated inquiry responses.

`POST /api/prior-auths` requires `priorauth:write`. It sends the saved order as a PAS request to `Claim/$submit` with `system/Claim.c`, then records the returned ClaimResponse through `PasDecisionService.track`. The submit timeout is configurable with `PAS_SUBMIT_TIMEOUT` (default 60 seconds). Repeating the submission for a tracked order returns the current status. `GET /api/prior-auths?patientId=` requires `priorauth:read` and returns the chart's tracked orders as JSON DTOs. Both permissions are granted to clinicians and administrators. [ADR 0002](adr/0002-fhir-at-the-payer-boundary.md)

`GET /api/prior-auths/{orderId}/documents` lists eligible chart documents for the order's patient. On submit, clinic-api checks the patient's active coverage with this payer and rereads each selection to verify patient ownership and eligibility. The dialog can send up to ten same-patient report summaries and visit notes. Diagnostic report selections generate progress notes that identify the source report and quote its recorded conclusion.

Unsolicited documents go in the original PAS request as inline PAS DocumentReferences referenced by `Claim.supportingInfo:AdditionalInformation`. Payer-api checks each document subject against the Claim patient, then saves the Claim and attachments together. The reviewer sees them on the authorization's review page. [PAS Claim supporting information](https://hl7.org/fhir/us/davinci-pas/2.2.1/en/StructureDefinition-profile-claim-definitions.html#Claim.supportingInfo:AdditionalInformation)

The tracker conditionally creates one provider HAPI Bundle per clinic Claim identifier. The Bundle stores the minimum inquiry context and current ClaimResponse, excluding the submitted documentation and claim lines. The webhook and the scheduled poll (default one minute, configurable with `PAS_DECISION_POLL_INTERVAL`) refresh pending records from `Claim/$inquire`. The clinic checks the returned patient, provider, payer and authorization reference before applying a final result. An Inbox Flag's conditional create makes replay safe even if the decision write has to be retried after a clinician acknowledges the Flag.

The record's `timestamp` keeps the submitted Claim's `created` time. The clinic computes the decision due time from it and the Claim priority with the same rule as payer-api's `SlaClock`: 72 hours for an expedited (`stat`) request and 7 calendar days for a standard one ([CMS-0057-F](https://www.federalregister.gov/documents/2024/02/08/2024-00895/medicare-and-medicaid-programs-patient-protection-and-affordable-care-act-advancing-interoperability-and-improving-prior-authorization-processes)). Decision: the clinic computes the due time instead of reading it from the payer, because the PAS ClaimResponse profile has no element for it. When a refresh finds no decision after the due time, including when the payer is unreachable, the clinic raises one `prior-auth-decision-overdue` Inbox Flag that references only the Patient and the submission record Bundle, and tags the record so later polls skip it. A request that already has a decision never raises it.

The clinician app shows the status on the order, including the authorization number for an approval or the reason for a denial. The status comes from the PAS item review actions and applies to the order. Final decisions reach the clinician Inbox through the same tracker whether returned at submission or discovered through inquiry. An approval in the Inbox includes its authorization number when the payer supplies one. [PAS 2.2.1 submit response](https://hl7.org/fhir/us/davinci-pas/2.2.1/en/specification.html#prior-authorization-response)

Decision: this internal signal follows ADR 0003 and uses a payloadless R4 rest-hook to limit data on the notification channel. PAS 2.2.1's external subscription contract uses the topic-based R5 backport, a sending-organization filter, and the full PAS response bundle. [FHIR R4 Subscription.channel.payload](https://hl7.org/fhir/R4/subscription-definitions.html#Subscription.channel.payload), [PAS 2.2.1 subscription requirements](https://hl7.org/fhir/us/davinci-pas/2.2.1/en/specification.html#subscription)

### CDex attachment requests

A utilization management reviewer uses **Request documents** on a pended authorization. The payer looks up the submitting provider and member from the saved request. Only the enrolled clinic's authenticated submissions with its configured organization NPI can use this delivery path. The payer creates a CDex 2.1.0 coded Task for a progress note and uses the original Claim business identifier to associate the request. [CDex coded attachment requests](https://hl7.org/fhir/us/davinci-cdex/STU2.1/requesting-attachments-code.html)

Clinic-api accepts `POST /fhir/Task` with `application/fhir+json`. It checks the system credential and matches the Task to the locally pending authorization, member, provider and configured payer. It conditionally creates the Task and the clinician Inbox Flag in one FHIR transaction. A retry reuses both records. The Task makes the pending order show **Documents requested**. A later final PAS decision takes precedence. Each request to the FHIR boundary writes an AuditEvent with the HTTP outcome.

Configure `CDEX_CLINIC_URL` and `CDEX_CLINIC_NPI` on the payer. Configure the same `CDEX_PAYER_ID`, `CDEX_PAYER_SUBMISSION_URL` and `CDEX_SYSTEM_SECRET` on both APIs. The system credential has a two-minute expiry, clinic audience and `system/Task.c` scope. Use a dedicated secret of at least 32 bytes and HTTPS outside local development. The Task's submission URL is compared with the configured payer URL. The clinic does not dereference URLs from inbound requests.

For an outstanding request, the clinician selects finalized diagnostic report summaries or visit notes from the Inbox. The clinic verifies the request against the local authorization and verifies every selected record against the same patient before sending. The authenticated CDex operation at `POST /fhir/Claim/$submit-attachment` accepts inline text in DocumentReferences. It associates each document with the authorization using the Task's case and business identifiers and checks the submitting system against the original Claim. [CDex Submit Attachment](https://hl7.org/fhir/us/davinci-cdex/STU2.1/OperationDefinition-submit-attachment.html)

The clinic renders a selected report conclusion as a plain-text progress note and identifies the source report in the note. The demo seed supplies the published Progress Note LOINC code and its document-scale property for US Core validation. The payer stores the documents and supporting information links in a version-checked FHIR transaction. Until the final submission, the claim stays outside the actionable review queue. The final submission returns it to the queue, and the clinic completes its Task when the payer confirms receipt. A replay of the same document content reuses the stored links. Outside local development, configure the clinic's existing payer client with `system/Claim.c`.

### Provider Access bulk export

A registered provider client reads or searches its own PDex Provider Group, which
conforms to ATR. Each registration binds the client to one in-network Organization
and its attribution list. A payer-private Group holds member opt-outs. The
provider-facing list excludes any current opt-out, including a member still present
in the source attribution list.

The client sends `Prefer: respond-async` to `Group/{id}/$export` or posts FHIR
Parameters to `Group/{id}/$davinci-data-export`. The permitted patient set is
fixed before HAPI starts its asynchronous job. HAPI's `Patient/$export` receives
those exact patient references, so an addition to an attribution list while the
job is queued cannot widen the request. An empty intersection produces an empty
manifest. The payer records the requesting client and member set in an AuditEvent.
[PDex Provider Access](https://hl7.org/fhir/us/davinci-pdex/STU2.2/provider-access-api.html)

The kick-off response provides a payer-api polling URL in `Content-Location`.
The completed manifest links to payer-api download URLs. The original client
needs the same Group and resource scopes when polling and downloading. The payer
rechecks current affiliation and attribution, including opt-outs, before each
request. It may refuse an already-generated file if a member stops sharing. The
single-instance prototype keeps job ownership and its manifest for up to 24
hours or until the payer-api restarts. Clients can submit a new request after expiry.

Provider downloads retain PDex prior authorization decisions and use CARIN
Basis claims profiles with financial amounts removed. The HAPI files stay on
the payer's internal FHIR store.

### Clinic import

A clinic administrator starts the registered group's export from **Payer data
import** in the clinician app. The page polls clinic-api, which honors the
payer's `Retry-After` and authenticates each status and NDJSON request. The
clinic accepts poll and download links only for the original group and payer
origin. Payer jobs remain scoped to the client and authorized patients.

Clinic-api matches the exported Patient to an existing clinic chart using the
payer's member identifier on clinic Coverage and the Patient birth date. It
keeps clinic Patient and Coverage records as the matching anchors, and skips
clinical rows when the match is missing or ambiguous. Clinical rows can include
Condition, Encounter, ExplanationOfBenefit, MedicationDispense and Observation.
Source references remain scoped to the payer unless the import can resolve
them to a clinic resource. Resource IDs derived from payer identity and
revision tags let retries reuse the same resources. A provider HAPI transaction
writes changed rows with Provenance documenting the administrator, import time,
activity, source resource and versioned clinic target. The provider HAPI
`auto_version_reference_at_paths` setting resolves `Provenance.target` to the
version written by the transaction. The provider HAPI parser preserves that
version on reads. The imported resource retains the payer revision in
`meta.source` when supplied.

The `dev` profile defaults `CLINIC_PAYER_PROVIDER_ACCESS_GROUP` to
`praxis-clinic-attribution` and requests Group and resource read scopes.
Other deployments configure the group and set `CLINIC_PAYER_SCOPE` when the
payer registers the clinic client for Provider Access.

### Public Plan-Net directory

Payer-api serves unauthenticated FHIR read, versioned read and search at `/fhir/{resourceType}` for the [Plan-Net 1.2.0 capability statement](https://hl7.org/fhir/us/davinci-pdex-plan-net/STU1.2/CapabilityStatement-plan-net.html) types. This includes OrganizationAffiliation and the Network profile of Organization. `/fhir/metadata` lists their profiles, search fields and allowed inclusions. Other operations keep their existing SMART scope checks.

The payer HAPI stores the directory. The Plan-Net profile is the publication marker applied to the curated provider directory records. Search is restricted to those profiles, and reads and included resources are checked for the corresponding profile. The directory publishes practice details, links and contact information. Connection headers are omitted from public Endpoint representations.

The payer app reads the same published practitioner roles through its staff-only JSON `GET /api/directory?specialty=&city=`. The clinic app uses its own `GET /api/directory?patientId=&specialty=&city=`, protected by `order:write`. It resolves the chart’s active coverage with the configured payer to a unique active InsurancePlan by plan name and searches the plan’s networks. Calls to the public Plan-Net endpoint carry no patient or member identifiers. Both app APIs return provider names, specialties, practice locations and organizations.

### Public drug formulary

Payer-api publishes the drug catalog as unauthenticated FHIR read and search for PayerInsurancePlan and Formulary (`InsurancePlan`), FormularyItem (`Basic`), FormularyDrug (`MedicationKnowledge`) and coverage location (`Location`). The [US Drug Formulary 2.1.0 capability statement](https://hl7.org/fhir/us/davinci-drug-formulary/STU2.1/CapabilityStatement-usdf-server.html) defines the search fields and inclusions. Both public catalogs use exact profile canonicals to constrain what the payer HAPI can return.

The seed adds a drug coverage benefit and a reference to the published formulary to the existing Praxis Gold PPO InsurancePlan. FormularyItems link each drug to the formulary and provide tier, authorization and quantity-limit information independently of any patient or member. The payer HAPI expands the three Formulary 2.1.0 ValueSets against the seeded RxNorm term types. Their definitions stay as published. HAPI stores the expansions in its database and persists the Lucene property index in the `payer-search` Compose volume. The seed rebuilds the terminology index when preparing a new fragment release so existing databases gain search documents for previously imported concepts.

The clinician medication dialog queries clinic-api for the patient's current plan. Clinic-api resolves the exact plan and its published formulary references, then searches the associated FormularyItems with their MedicationKnowledge entries. Only the public plan and medication search terms go to payer-api. Tier, prior authorization and quantity limits come from the matched FormularyItem and are returned as JSON hints. [Formulary server capability statement](https://hl7.org/fhir/us/davinci-drug-formulary/STU2.1/CapabilityStatement-usdf-server.html)

## 4. What we reuse instead of building

| Need                                               | Reused                                                                                                      |
| -------------------------------------------------- | ----------------------------------------------------------------------------------------------------------- |
| Bulk export for Provider Access and Payer-to-Payer | HAPI JPA `$export` (`hapi.fhir.bulk_export_enabled`). payer-api only authorizes the request and proxies it. |
| Profile validation                                 | HAPI `$validate` against the IG packages loaded into the payer HAPI; the HL7 validator CLI in CI            |
| Decision notifications                             | rest-hook `Subscription`, the same pattern as the high BP alerts (`HighBpAlertService`, `AlertController`)  |
| Auth                                               | clinic-api's `JwtConfig`, `TokenService` and `RolePermissions` patterns; `libs/auth` in payer-app           |
| Seeding and e2e                                    | `apps/seed-demo-data`, `libs/e2e-support`                                                                   |

## 5. Implementation guides

The payer HAPI (`hapi-fhir-payer` in `infra/docker-compose.yml`, HAPI 8.12.0; the provider HAPI stays on 7.4.0) installs these packages at startup with `installMode: STORE_AND_INSTALL`. Versions were checked on packages.fhir.org on 2026-11-07, and all of them are FHIR R4.

| Package                            | Version          | Note                                                                                                                                                                        |
| ---------------------------------- | ---------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| hl7.fhir.us.core                   | 7.0.0            | 9.0.0 is the latest, but every Da Vinci IG below is built on 7.0.0                                                                                                          |
| hl7.fhir.us.davinci-hrex           | 1.2.0            |                                                                                                                                                                             |
| hl7.fhir.us.davinci-crd            | 2.2.1            |                                                                                                                                                                             |
| hl7.fhir.us.davinci-dtr            | 2.2.0            | the registry's 3.0.1 is an STU3 package                                                                                                                                     |
| hl7.fhir.us.davinci-pas            | 2.2.1            |                                                                                                                                                                             |
| hl7.fhir.us.davinci-cdex           | 2.1.0            |                                                                                                                                                                             |
| hl7.fhir.us.davinci-pdex           | 2.2.0            |                                                                                                                                                                             |
| hl7.fhir.us.carin-bb               | 2.2.0            |                                                                                                                                                                             |
| hl7.fhir.us.davinci-pdex-plan-net  | 1.2.0            |                                                                                                                                                                             |
| hl7.fhir.us.davinci-drug-formulary | 2.1.0            |                                                                                                                                                                             |
| hl7.fhir.us.davinci-atr            | 2.1.0            |                                                                                                                                                                             |
| hl7.terminology.r4                 | 7.1.0            | shared dependency                                                                                                                                                           |
| hl7.fhir.uv.extensions.r4          | 5.3.0-ballot-tc1 | shared dependency; DTR 2.2.0 and SDC 4.0.0 need it for `questionnaire-supportHyperlink`                                                                                     |
| hl7.fhir.uv.sdc                    | 4.0.0            | profiles behind the DTR Questionnaire and Library profiles                                                                                                                  |
| hl7.fhir.uv.xver-r5.r4             | 0.1.0            | StructureDefinitions only: the SDC Questionnaire profiles slice on R5 cross-version extensions, and 10 of its ValueSets have ids over HAPI's 64-character limit (HAPI-0521) |

How the packages are loaded:

- `install_transitive_ig_dependencies` is off. Some IGs depend on older releases of each other (CDex 2.1.0 on PAS 2.1.0, ATR and Formulary on HRex 1.1.0), so transitive installs would load two versions of the same profiles, along with VSAC and the US Core 3.1.1 and 6.1.0 packages. Only the packages above are installed.
- HAPI stores only `active` conformance resources as REST resources. Draft ones (for example the CRD hook contexts, `PASTempCodes`, `hrex-patient-demographics` and `hrex-consent`) are not searchable, but they stay in the package cache and `$validate` still uses them.
- The payer HAPI runs 8.12.0 because 7.4.0's validator rejects valid PAS 2.2.1 request bundles, the IG's own `ReferralAuthorizationBundleExample` among them: the `entry:Claim` profile choice fails with bogus extension counts. For an existing 8.12.0 payer database, the terminology seed can restore missing native concepts in place.
- On a fresh database, the payer HAPI installs the packages before it serves metadata. Allow at least six minutes for a cold start. The compose healthcheck has a ten-minute start period.
- Bulk export (`$export`), rest-hook subscriptions and request validation are on. Requests that fail validation get a 422 with an `OperationOutcome`.

`bash infra/payer/smoke.sh` checks that one profile per IG (the PAS Claim profile first) resolves to exactly one `StructureDefinition`, and that `$export` is in the CapabilityStatement. `PAYER_FHIR_URL` and `WAIT_SECONDS` override the defaults.

## 6. Coverage rules

`payer-api/src/main/resources/coverage-rules.yaml` is the one rules source for CRD, DTR and PAS ([ADR 0007](adr/0007-one-coverage-rules-source.md)). `CoverageRuleService` loads it at startup and refuses to start on an invalid file. Lookups are by code system + code, and an unknown code means "no PA needed". These codes are the canonical ones for the §5 demo orders, seeds and fixtures.

| Service                              | System                                                    | Code        | PA                      | Docs | Questionnaire                |
| ------------------------------------ | --------------------------------------------------------- | ----------- | ----------------------- | ---- | ---------------------------- |
| CBC                                  | `http://loinc.org`                                        | `58410-2`   | no                      | no   |                              |
| Thyroid panel (free T4 + TSH)        | `http://loinc.org`                                        | `24348-5`   | no                      | no   |                              |
| Continuous glucose monitor           | `http://www.cms.gov/Medicare/Coding/HCPCSReleaseCodeSets` | `E2103`     | yes                     | yes  | `continuous-glucose-monitor` |
| Polysomnography                      | `http://snomed.info/sct`                                  | `60554003`  | yes                     | yes  | `polysomnography`            |
| Polysomnography (PAS claim line)     | `http://www.ama-assn.org/go/cpt`                          | `95810`     | yes                     | yes  | `polysomnography`            |
| Echocardiogram                       | `http://snomed.info/sct`                                  | `40701008`  | yes                     | yes  | `echocardiogram`             |
| Echocardiogram (PAS claim line)      | `http://www.ama-assn.org/go/cpt`                          | `93306`     | yes                     | yes  | `echocardiogram`             |
| MRI lumbar spine without contrast    | `http://www.ama-assn.org/go/cpt`                          | `72148`     | yes                     | yes  | `mri-lumbar-spine`           |
| Cardiac stress test                  | `http://snomed.info/sct`                                  | `76746007`  | yes                     | no   |                              |
| Cardiac stress test (PAS claim line) | `http://www.ama-assn.org/go/cpt`                          | `93015`     | yes                     | no   |                              |
| Emergency services (PAS claim line)  | `https://codesystem.x12.org/005010/1365`                  | `86`        | yes, waived when `stat` | no   |                              |
| Emergency cardiac workup             | `http://snomed.info/sct`                                  | `276341003` | yes, waived when `stat` | no   |                              |

- Questionnaire canonicals are `http://praxishealthplan.example/fhir/Questionnaire/<name>`. The order forms, their CQL Libraries (`Library/<name>-prepopulation`) and ValueSets live in `terminology/questionnaires/`, `terminology/libraries/` and `terminology/valuesets/`; the golden tests read those files and `payer-terminology.feature` seeds them into the payer HAPI. The `autoApproveCriteria` linkIds are required items in them (`DtrQuestionnaireFixturesTest`).
- `POST /fhir/Questionnaire/$questionnaire-package` (DTR, `system/Questionnaire.r`, system tokens only) looks up each `order` code here and adds any requested `questionnaire` canonicals. A `context` id is a CRD `coverage-assertion-id`: CRD keeps every assertion that asks for documentation as a `CoverageEligibilityResponse` in the payer HAPI ([ADR 0008](adr/0008-crd-assertions-as-dtr-context.md)), and the package adds the Questionnaire that assertion named. Each form comes back as a `packagebundle`: the Questionnaire, an empty `in-progress` QuestionnaireResponse for the coverage and orders, then the `cqf-library` Libraries and the `answerValueSet` ValueSets from the payer HAPI. ValueSets that list their codes are expanded again with the current timestamp (DTR oper-15). The forms name their Libraries and ValueSets with version-specific canonicals (oper-16). An `outcome` explains orders that need no documentation and anything missing. `changedsince` leaves out packages that haven't changed. A Coverage whose member id the payer doesn't know, or a context id the payer didn't issue for that member, gets a 422 OperationOutcome (DTR spec-130).
- `Questionnaire/home-oxygen` is an adaptive form (DTR AdaptiveQuestionnaire-Search profile). No order rule asks for it, so clients request it by canonical. It has no items: its `derivedFrom` names `Questionnaire/home-oxygen-questions`, a standard form with every question in sections. Its package has an empty QuestionnaireResponse with a contained Questionnaire derived from the adaptive one, the question set's ValueSets and Libraries, and `questionnaireAdaptive` set to the FHIR base the client called (DTR spec-23 to spec-25).
- `POST /fhir/Questionnaire/$next-question` (SDC, `system/Questionnaire.r`, system tokens only) takes that QuestionnaireResponse, directly or in Parameters. It checks the answers against the stored question set, not against the form the client sent, and lists what is wrong in a 400 OperationOutcome (spec-147). It then adds every section whose `enableWhen` holds, up to the first one that depends on an answer it has just asked for (spec-36). With no section left, the response comes back `completed`. Nothing is stored. No `coverage-information` is added: DTR allows it only after CRD put one on the order (spec-43), and the operation gets no order.
- `GET` or `POST /fhir/ValueSet/$expand` (`system/Questionnaire.r`, system tokens only) takes `url`, with or without a version, and an optional `filter` on the display text. A ValueSet that lists its codes is expanded from them; the payer HAPI expands any other, and a 422 says when a code system it draws on is not loaded. The answer has the current timestamp and only active codes (oper-5).
- `POST /fhir/Questionnaire/$log-questionnaire-errors` (DTR, same scope, system tokens only) takes the `questionnaire` canonical and an `operationOutcome` with the issues a DTR client hit. payer-api logs the Questionnaire, issue codes and expression paths, but not the diagnostics text, and answers with an informational OperationOutcome.
- `emergencyExempt` waives PA for `stat` orders only. An `urgent` order still needs PA, on the expedited clock.
- `autoApproveCriteria` test DTR answers by `linkId` with `EQUALS`, `AT_LEAST` or `AT_MOST`. All met: auto-approve. An unmet criterion with a `denialReason`: deny with that reason. Otherwise, or with no criteria: pend for review. The CGM needs a diabetes diagnosis and insulin treatment; the MRI is denied under 6 weeks of conservative therapy and auto-approved only with a neurological deficit.

## 7. Out of scope

- X12 278 translation ([ADR 0004](adr/0004-fhir-pas-without-x12.md)).
- Real claims adjudication and payment. `ExplanationOfBenefit` history is seeded.
- Production-grade identity (UDAP dynamic registration, a real IdP). Tokens come from payer-api itself ([ADR 0006](adr/0006-payer-auth.md)).
