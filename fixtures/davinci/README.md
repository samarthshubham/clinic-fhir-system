# Golden Da Vinci fixtures

Shared wire-format examples for clinic-api and payer-api ([test strategy §2](../../docs/16-payer-test-strategy.md)). Both Maven modules put `fixtures/` on the test classpath, so tests load them as `/fixtures/davinci/<folder>/<file>.json`. The CI job `ig-validate` (`.github/scripts/ig-validate.sh`) validates every file here, plus the FHIR that mapper tests write to `target/fhir-out/`, against the IG packages in `infra/docker-compose.yml`, checking codes with tx.fhir.org. The few validator messages it suppresses are listed, with the reason, in `.github/scripts/ig-validate-advisor.txt`.

Changing a golden file is a contract change; say so in the PR.

## Provenance

Each file starts from an example in the published IG package (all CC0-1.0) and is adapted to the demo identities: Praxis Health Plan (`http://praxishealthplan.example/fhir`), member ids `PHP-#####`, Luhn-valid fictional NPIs, and the canonical order codes in [docs/11 §6](../../docs/11-payer-architecture.md#6-coverage-rules).

| File | Source example | Package |
|---|---|---|
| `crd/coverage.json` | `Coverage/example` | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/service-request.json` | `ServiceRequest/example` | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/order-sign-request.json` | `Binary/CRDServiceRequest` (order-sign hook request), with an MRI lumbar spine order for Sandra Okafor | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/order-sign-request-covered.json` | the same request with a CBC order for Priya Nair | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/order-sign-response-pa-needed.json` | `Binary/CRDServiceResponse3` (coverage-information `systemAction`), payer-api's answer to `order-sign-request.json` | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/order-sign-response-covered.json` | `Binary/CRDServiceResponse3`, payer-api's answer to `order-sign-request-covered.json` | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/appointment-book-request.json` | `crd/order-sign-request.json` with the MRI as a proposed `Appointment` (`profile-appointment-no-order`) in `context.appointments` (`profile-bundle-appointment`); the Patient and Practitioner are contained in the Appointment so its participant slices resolve; their ids sort in the same order as their resource types, which the Inferno CRD kit needs to compare the returned Appointment. Built by clinic-api from `AppointmentMapper` output plus the MRI `serviceType` | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/appointment-book-request-unassigned.json` | the request clinic-api builds when the front desk books an appointment without a practitioner: `userId` and the practitioner prefetch are the front desk login's staff Practitioner, the primary performer is a contained `profile-location` for the clinic, and there is no `serviceType` | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/appointment-book-response-pa-needed.json` | `Binary/CRDServiceResponse3`, payer-api's answer to `appointment-book-request.json` | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/cds-services-discovery.json` | payer-api's `GET /cds-services` document (CDS Hooks discovery, not a FHIR resource): every service with its prefetch templates, `davinci-crd.version` and the `coverage-info` configuration option the CRD test kit requires on each primary hook | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/encounter-start-request.json` | `crd/order-sign-request.json` with an in-progress MRI `Encounter` (`profile-encounter`) in `prefetch.encounter` | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/encounter-start-response-pa-needed.json` | `Binary/CRDServiceResponse3`, payer-api's answer to `encounter-start-request.json` | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/order-dispatch-request.json` | `crd/order-sign-request.json` with the MRI order active and dispatched to an imaging center, in `prefetch.dispatchedOrders`, and its fulfillment `Task` (`profile-task-dispatch`) in `context.fulfillmentTasks` | hl7.fhir.us.davinci-crd#2.2.1 |
| `crd/order-dispatch-response-pa-needed.json` | `Binary/CRDServiceResponse3`, payer-api's answer to `order-dispatch-request.json` | hl7.fhir.us.davinci-crd#2.2.1 |
| `dtr/questionnaire-package-input.json` | `Parameters/QuestionnairePackageInputParamsExample` | hl7.fhir.us.davinci-dtr#2.2.0 |
| `dtr/questionnaire-package-output-cgm.json` | `Parameters/QuestionnairePackageOutputParamsExample`; payer-api's answer to `questionnaire-package-input.json` | hl7.fhir.us.davinci-dtr#2.2.0 |
| `dtr/questionnaire-package-output-home-oxygen.json` | `Bundle/home-o2-questionnairepackage-bundle`; payer-api's package for the adaptive home oxygen form, with an empty contained form | hl7.fhir.us.davinci-dtr#2.2.0 |
| `dtr/next-question-input.json` | `Parameters/NextQuestionInputParamsExample`: the home oxygen form for Ramon Castillo with its first section answered | hl7.fhir.us.davinci-dtr#2.2.0 |
| `dtr/next-question-output.json` | `QuestionnaireResponse/home-o2-adaptive-questionnaireresponse`; payer-api's answer to `next-question-input.json` | hl7.fhir.us.davinci-dtr#2.2.0 |
| `dtr/next-question-completed-output.json` | `QuestionnaireResponse/home-o2-adaptive-questionnaireresponse`; payer-api's completed home oxygen form, without the optional reviewer notes | hl7.fhir.us.davinci-dtr#2.2.0 |
| `terminology/questionnaires/questionnaire-*.json`, `terminology/libraries/library-*.json`, `terminology/valuesets/valueset-*.json` (outside this folder; the golden tests read them from `terminology/`, and the seed loads the same files) | `Questionnaire/home-o2-std-questionnaire`, written for the four §6 orders, plus the adaptive `home-oxygen` form (`Questionnaire/AdaptiveSearchExample`) with its question set and indications; SNOMED codes checked with tx.fhir.org | hl7.fhir.us.davinci-dtr#2.2.0 |
| `dtr/qr-mri-completed.json` | clinic-api output (`DtrServiceTest`): Sandra Okafor's completed MRI documentation as stored in the provider HAPI, linked to the order with `qr-context`; prefilled answers keep `auto-client`, changed ones are `override` or `manual` with the practitioner as author | hl7.fhir.us.davinci-dtr#2.2.0 |
| `pas/request-polysomnography.json` | `Bundle/ReferralAuthorizationBundleExample`, a polysomnography request for Gerald Horton (claim line CPT 95810 only, see below) | hl7.fhir.us.davinci-pas#2.2.1 |
| `pas/request-cardiac-stress-test.json` | Polysomnography request adapted to Tony Stark and CPT 93015. The demo seed backdates the request before submitting it. | hl7.fhir.us.davinci-pas#2.2.1 |
| `pas/request-mri.json` | `pas/request-polysomnography.json` with an MRI lumbar spine request for Sandra Okafor, a CRD coverage assertion on the order and her DTR QuestionnaireResponse (4 weeks of conservative therapy) in `supportingInfo` | hl7.fhir.us.davinci-pas#2.2.1 |
| `pas/request-mri-with-documents.json` | The MRI request with two PAS DocumentReferences, including a visit note and a progress note that summarizes a diagnostic report | hl7.fhir.us.davinci-pas#2.2.1 |
| `pas/request-cgm.json` | the same with a continuous glucose monitor request for Ramon Castillo and his DTR QuestionnaireResponse (diabetes, insulin-treated) | hl7.fhir.us.davinci-pas#2.2.1 |
| `pas/response-pended.json`, `response-denied.json`, `response-approved.json` | `Bundle/ReferralPendingAuthorizationResponseBundleExample`; payer-api's `Claim/$submit` answers to the polysomnography, MRI and CGM requests | hl7.fhir.us.davinci-pas#2.2.1 |
| `pas/inquire-request.json`, `pas/inquire-response.json` | The Gerald Horton polysomnography submission and its updated decision, profiled as a PAS inquiry request and a `Parameters` response containing a PAS inquiry response bundle | hl7.fhir.us.davinci-pas#2.2.1 |
| `cdex/task-request.json` | Coded attachment request emitted by CdexTaskBuilder | hl7.fhir.us.davinci-cdex#2.1.0 |
| `cdex/submit-attachment.json` | Coded attachment submission with inline text from the demo chart | hl7.fhir.us.davinci-cdex#2.1.0 |
| `cdex/task-attachment-request.json` | `Task/cdex-task-example19` | hl7.fhir.us.davinci-cdex#2.1.0 |
| `cdex/submit-attachment-parameters.json` | `Parameters/cdex-parameters-example4` | hl7.fhir.us.davinci-cdex#2.1.0 |
| `pdex/professional-claim-eob.json` | `ExplanationOfBenefit/EOBProfessional1` with local patient, coverage and claim identifiers | hl7.fhir.us.carin-bb#2.2.0 |
| `pdex/prior-authorization-eob.json` | `ExplanationOfBenefit/PDexPriorAuth1` | hl7.fhir.us.davinci-pdex#2.2.0 |
| `pdex/provider-attribution-group.json` | `Group/Example-PDex-Provider-Group`, with the Plan-Net clinic and a demo member | hl7.fhir.us.davinci-pdex#2.2.0, hl7.fhir.us.davinci-atr#2.1.0 |
| `pdex/export-*.ndjson` | Bulk Data output with a Patient, Coverage and the `prior-authorization-eob.json` fixture | Clinic import contract, using local Patient and Coverage as the match anchors |
| `pdex/provider-opt-out-group.json` | R4 Group used internally for provider sharing opt-outs | hl7.fhir.r4.core#4.0.1 |
| `pdex/member-match-in.json` | `Parameters/payer-multi-member-match-in` (one member), Northwind Mutual's HRex member match request for Ramon Castillo | hl7.fhir.us.davinci-pdex#2.2.0, hl7.fhir.us.davinci-hrex#1.2.0 |
| `pdex/member-match-in-no-consent.json` | The same request without its Consent. payer-api answers 422 | hl7.fhir.us.davinci-hrex#1.2.0 |
| `pdex/member-match-out.json` | `Parameters/member-match-out`; payer-api's answer to `member-match-in.json` | hl7.fhir.us.davinci-hrex#1.2.0 |
| `pdex/enrollment-provenance.json` | `Provenance/enrollment-php-10003`, the enrollment Provenance the seed records for each member Patient and Coverage; returned by a member `Patient?_revinclude=Provenance:target` search | hl7.fhir.us.core#7.0.0 |
| `plan-net/organization-payer.json` | `Organization/Acme` | hl7.fhir.us.davinci-pdex-plan-net#1.2.0 |
| `plan-net/insurance-plan.json` | `InsurancePlan/AcmeQHPGold` extended to the PayerInsurancePlan profile with a drug benefit and formulary reference | hl7.fhir.us.davinci-pdex-plan-net#1.2.0, hl7.fhir.us.davinci-drug-formulary#2.1.0 |
| `plan-net/practitioner.json` | `Practitioner/JoeSmith` | hl7.fhir.us.davinci-pdex-plan-net#1.2.0 |
| `plan-net/location-illinois.json` | State coverage area shared by both catalogs | hl7.fhir.us.davinci-pdex-plan-net#1.2.0, hl7.fhir.us.davinci-drug-formulary#2.1.0 |
| Other `plan-net/*.json` | Praxis directory, including the parent organization, clinic, network, clinicians, affiliations, campus and service locations, qualification issuer boards and the `Organization-address` SearchParameter that indexes `address.text` | hl7.fhir.us.davinci-pdex-plan-net#1.2.0 |
| `formulary/formulary.json` | `InsurancePlan/FormularyD1002` | hl7.fhir.us.davinci-drug-formulary#2.1.0 |
| `formulary/formulary-drug.json` | `MedicationKnowledge/FormularyDrug-1000091` | hl7.fhir.us.davinci-drug-formulary#2.1.0 |
| `formulary/formulary-item.json` | `Basic/FormularyItem-D1002-1000091` | hl7.fhir.us.davinci-drug-formulary#2.1.0 |

The Plan-Net directory seed resolves the fixture payer and plan ids to the existing payer HAPI ids. This preserves the references on already-seeded member coverage.

`provider/` holds what clinic-api builds for its own FHIR server (E0-S5).

The `pas/` requests code each required-bound CodeableConcept (claim line, `ServiceRequest.code`, diagnosis) with one code system, CPT/HCPCS and ICD-10-CM, because the payer HAPI's `$validate` rejects mixed codings ([docs/11](../../docs/11-payer-architecture.md#pas-claimsubmit)). `PasBundleBuilderTest` builds the MRI request from chart inputs and writes the generated request to `clinic-api/target/fhir-out/pas/` for profile validation. `ClaimSubmitInteropTest` submits the polysomnography, MRI and CGM fixtures and expects exactly the matching responses; the responses are dated 2026-08-20T15:15:05Z, the test's fixed clock, and their ClaimResponse ids come from the test's stubbed payer HAPI. The CodeSystems those codes need are in `terminology/codesystems/`, not here; `ig-validate` checks both folders.

The `crd/order-sign-*`, `crd/order-dispatch-*`, `crd/appointment-book-*` and `crd/encounter-start-*` files are CDS Hooks JSON, not FHIR resources. `GoldenFixturesTest` and `ig-validate` check the FHIR resources inside them (draft orders, prefetch and the updated orders in `systemActions`). `CdsHooksInteropTest` posts each request to payer-api and expects exactly the matching response; it writes what payer-api answered to `payer-api/target/cds-out/` for diffing. The responses are dated 2026-11-11, the test's fixed clock.

## Running the validator locally

```bash
bash .github/scripts/ig-validate.sh                    # fixtures + both modules' target/fhir-out
bash .github/scripts/ig-validate.sh fixtures/davinci/pas
```

The first run downloads `validator_cli.jar` (checked against a pinned SHA-256) and the IG packages into `~/.fhir/packages`, which takes a few minutes.
