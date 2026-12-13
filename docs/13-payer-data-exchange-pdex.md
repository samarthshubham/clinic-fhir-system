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
`GET /fhir/Patient?_revinclude=Provenance:target` adds the Provenance whose
targets the member may read. A Provenance that also names another member's
record is left out. The seed records an enrollment Provenance for each
member's Patient and Coverage.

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

A member who moves to a new health plan can ask it to pull their history from
Praxis Health Plan. In the demo, **Northwind Mutual** (payer id `NWM01`) is the
new payer. It is seeded as an Organization in the payer HAPI
(`payer-partners.feature`) and registered as the `northwind-mutual` OAuth client.
[PDex Payer-to-Payer](https://hl7.org/fhir/us/davinci-pdex/STU2.2/payertopayerexchange.html) ·
[HRex member match](https://hl7.org/fhir/us/davinci-hrex/OperationDefinition-member-match.html)

| Step           | Payer endpoint and result                                                                                                                                                                                                                                                                                                                    |
| -------------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Credential     | `POST /oauth/token` with `client_credentials`. The partner needs `system/Patient.r` for the match, plus read scopes for each exported type.                                                                                                                                                                                                  |
| Match          | `POST /fhir/Patient/$member-match` with the HRex `MemberPatient`, `CoverageToMatch`, `CoverageToLink` and `Consent` parameters. A unique match on the Praxis member id (or subscriber id), birth date, name and gender returns `hrex-parameters-member-match-out`: the `MemberIdentifier` (type `UMB`) and the `MemberId` Patient reference. |
| Refusal        | No consent, or a consent that cannot be complied with, returns `422` with an `OperationOutcome` and no member data (NFR-SEC-4). No match or several matches also return `422`.                                                                                                                                                               |
| Consent record | A complied-with consent is stored in the payer HAPI for the matched Patient, with the partner's Organization as recipient. A new match from the same partner replaces it.                                                                                                                                               |
| Export         | `GET /fhir/Patient/$export` (or `POST` with FHIR Parameters) with `Prefer: respond-async` and optional `exportType=hl7.fhir.us.davinci-pdex#payertopayer`, `_type`, `_since`, `_until` and `patient`. Poll `Patient/$export-status` and download from `Patient/$export-file`, as for Provider Access.                                        |

The consent decides what the partner receives:

- Only members whose stored consent is `active`, names the partner as
  recipient and covers today's date are exported. The payer rechecks this at
  every poll and download, so an expired or replaced consent stops the job.
- The source actor must be Praxis Health Plan (`PHP01`), the recipient the
  calling partner, the action `disclose` and the policy one of the HRex
  `#regular` or `#sensitive` URIs.
- With the `#regular` policy, resources labelled `R` or `V` in the HL7
  Confidentiality code system are left out of the files.
- Claims follow the Provider Access projection: provider remittance and
  member cost-sharing amounts are removed.

Decision: the match token uses `system/Patient.r` and a payer registration
(`payer.payer-to-payer.clients`) instead of the deprecated mTLS and dynamic
client registration flow, because PDex 2.2.0 marks mTLS as deprecated and the
project's auth model is SMART Backend Services ([ADR 0006](adr/0006-payer-auth.md)).

Decision: the stored copy of the consent carries no `hrex-consent`
`meta.profile`, because the payer HAPI's validator cannot match the
`policy:hrex` slice on HRex 1.2.0's anchor-URI policy codes. The request's
Consent is still checked against the profile rules listed above, and the
golden request passes `ig-validate`.

Decision: the member-scoped export is `Patient/$export` restricted to consented
members, because PDex 2.2.0 lists bulk `Patient/$export` as a retrieval method
after a single member match and [ADR 0003](adr/0003-reuse-hapi-features.md)
reuses the HAPI bulk export.

The [HRex collection](../payer-api/integration-tests/README.md) runs the match
with and without consent and starts the export.
