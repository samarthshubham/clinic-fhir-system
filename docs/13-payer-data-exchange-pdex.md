# Payer Data Exchange

The payer keeps its member chart, coverage and claims history in its own
FHIR store. Use payer-api on port 9095 to exercise access controls. The
backing HAPI endpoint on port 8081 is for local infrastructure and seeding.
[Payer architecture](11-payer-architecture.md) · [PDex 2.2.0](https://hl7.org/fhir/us/davinci-pdex/STU2.2/)

## Patient Access

Start and seed the local stack, then sign into the patient app on port
4300 using the dev **Priya Nair** button. Open **My insurance** for the plan,
claims history and prior authorization summaries. The browser calls
`GET /api/patients/{id}/insurance` on clinic-api for the signed-in patient.

Clinic-api derives a unique member identifier from the patient’s Praxis
chart coverage and sends it with the chart birth date. The registered
confidential client gets a short-lived `patient/*.rs` credential for the
matched payer Patient and uses it on the server.
[Member grant form and scope rules](15-payer-auth.md#4-members-patientrs-and-the-patient-claim)

Payer-api serves member-scoped Patient, Coverage, ExplanationOfBenefit,
Condition, Encounter, Observation and MedicationDispense reads and searches.
Direct reads outside the authenticated compartment receive a FHIR
`OperationOutcome`. Searches apply the authenticated member compartment.
Seeded claim history uses CARIN profiles, and published prior authorizations
use the PDex prior authorization ExplanationOfBenefit profile.

## Provider Access and clinic import

The registered provider receives only its attributed cohort. In dev,
`clinic-api` is registered for `praxis-clinic-attribution`. The list
conforms to ATR and filters members who opted out. Request `system/Group.r`
plus read permissions for the exported resource types. Group search requires
`system/Group.s`. [PDex Provider Access](https://hl7.org/fhir/us/davinci-pdex/STU2.2/provider-access-api.html)

| Step              | Payer endpoint and result                                                                                                                                                                                                                                              |
| ----------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Discover the list | `GET /fhir/Group` or `GET /fhir/Group/{id}` returns the registered provider's filtered attribution list.                                                                                                                                                               |
| Start export      | `GET /fhir/Group/{id}/$export`, or `POST /fhir/Group/{id}/$davinci-data-export` with FHIR Parameters. Both require `Prefer: respond-async`. Use a comma-separated `_type` such as `Patient,ExplanationOfBenefit`. The `202` supplies a `Content-Location` polling URL. |
| Poll              | Follow `Content-Location` with the provider credential. A running job replies `202` with `Retry-After`. A complete job replies `200` with an output manifest.                                                                                                          |
| Download          | Follow the manifest URLs using the same registered client and resource permissions. Records arrive as `application/fhir+ndjson`. The payer rechecks attribution, opt-out and scopes at poll and download time.                                                         |

Sign into the clinician app on port 4200 as **Admin**, open **Payer data
import** and start the import. The UI starts a new provider export and polls
clinic-api. The clinic matches each payer Patient against a unique chart using
member identifier and birth date. It uses the clinic Patient and Coverage as
matching anchors and writes eligible imported resources and version-specific
Provenance together. Repeating an import of the same revisions reports
unchanged records.

The [PDex, ATR, CARIN and US Core collections](../payer-api/integration-tests/README.md)
provide seeded wire examples. The [payer OpenAPI reference](../payer-api/openapi.yaml)
lists job URLs, content types and scopes.

## Payer-to-Payer

Consent-aware HRex `Patient/$member-match` and subsequent member-scoped
payer export are the scope of E6-S6. The current HRex collection retrieves
the shared Coverage profile from the payer HAPI. The
[conformance gap table](16-payer-test-strategy.md#4-known-conformance-gaps)
also covers Patient Access findings from the released Inferno suite.
[Payer-to-Payer story](https://github.com/samarthshubham/clinic-fhir-system/issues/100)
