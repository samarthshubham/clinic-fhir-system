# Prior authorization with CRD, DTR, PAS and CDex

The clinician starts with an order in the clinic chart. The payer checks
coverage requirements, supplies the documentation form and adjudicates the
request. Both organizations use separate FHIR stores.
[Payer architecture](11-payer-architecture.md)

## Run the MRI journey

Start and seed the stack using the [quick start](../README.md#start-everything).
The [cross-app Cypress feature](../care-platform/apps/clinician-app-e2e/src/features/journeys/prior-auth.feature)
creates its own patient, active Praxis Gold PPO coverage and visit note. Use
that feature as the reproducible walkthrough, or follow it with an active
Praxis member and a new CPT `72148` order.

1. In the clinician app, sign **MRI lumbar spine without contrast** under
   Imaging. Expect **PA needed** and the coverage card. Open documentation
   and check that the chart diagnosis is prefilled. Enter seven weeks of
   conservative therapy and no neurological deficit or prior imaging, then
   complete the form.
2. Submit the authorization with place of service `11`. These answers produce
   **Pended**. The reviewer's queue shows the request with its deadline and
   time remaining, and the order in the clinician care panel shows the same
   decision due time. Request documents from the review details.
3. From the clinician Inbox, open the document request and attach a visit
   note for this patient. In the payer queue, reopen the request, inspect the
   attachment and approve. The payer writes decision Provenance for the
   exact stored ClaimResponse version.
4. Confirm that the clinician Inbox and the patient's **My insurance** show
   the same approval number. The payer sends a rest-hook notification, then
   clinic-api retrieves the current decision using `Claim/$inquire`.
   Scheduled inquiry covers missed notifications.

For the seeded breach case, open the reviewer queue and find Tony Stark's
backdated cardiac stress test. The payer computes a 72-hour expedited or
seven-day standard deadline. A manual denial requires both a reason code and
text.

## Wire contract

| Call                                                 | Who can call                                         | Result                                                                                                                                                                                                                                                                                                                                                                                                                         |
| ---------------------------------------------------- | ---------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `GET /cds-services`                                  | Public                                               | CRD discovery and prefetch templates for `order-sign`, `order-select`, `appointment-book`, `encounter-start` and `order-dispatch`, with the `coverage-info` configuration option on each.                                                                                                                                                                                                                                      |
| `POST /cds-services/{id}`                            | System with `system/Coverage.r`, or a trusted CDS client JWT | CDS Hooks cards and system actions. Clinic-api calls order-sign and appointment-book for active coverage with the configured payer. On timeout it preserves the order with coverage unknown.                                                                                                                                                                                                                                   |
| `POST /fhir/Questionnaire/$questionnaire-package`    | System with `system/Questionnaire.r`                 | FHIR Parameters containing package Bundles with the form, initial QuestionnaireResponse and dependent Libraries or ValueSets. Clinic-api evaluates `x-fhir-query` variables and `text/cql` or `text/cql-identifier` expressions (package CQL Libraries, `cqf-fhir-cr`), and FHIRPath where a form uses it, against the chart and records answer origin. A CRD `coverage-assertion-id` works as the `context` input. An unknown member or context id gets a 422 OperationOutcome. |
| `POST /fhir/Questionnaire/$next-question`            | System with `system/Questionnaire.r`                 | The adaptive form's QuestionnaireResponse with the next sections in its contained Questionnaire, or `completed` when none are left. Invalid answers get a 400 OperationOutcome. The seeded example is `Questionnaire/home-oxygen`.                                                                                                                                                                                             |
| `GET` or `POST /fhir/ValueSet/$expand`               | System with `system/Questionnaire.r`                 | The ValueSet with its active codes as of now, narrowed by an optional display text `filter`.                                                                                                                                                                                                                                                                                                                                   |
| `POST /fhir/Questionnaire/$log-questionnaire-errors` | System with `system/Questionnaire.r`                 | Informational OperationOutcome. The payer logs which Questionnaire failed and the issue codes and paths a DTR client reported.                                                                                                                                                                                                                                                                                                 |
| `POST /fhir/Claim/$submit`                           | System with `system/Claim.c`                         | Validated PAS response Bundle with item review actions. Reusing the original Claim identifier returns the first response without inserting another authorization.                                                                                                                                                                                                                                                              |
| `POST /fhir/Claim/$inquire`                          | System with `system/Claim.r`                         | FHIR Parameters containing matching response Bundles. Use the original Claim identifier or payer authorization number with matching member and provider information.                                                                                                                                                                                                                                                           |
| `POST /fhir/Task` on clinic-api                      | Payer with the dedicated `system/Task.c` credential  | CDex document request correlated to the clinic authorization.                                                                                                                                                                                                                                                                                                                                                                  |
| `POST /fhir/Claim/$submit-attachment`                | The original submitting system with `system/Claim.c` | CDex attachment receipt. The clinic checks the selected records belong to the same patient. Final submission makes the request actionable in the queue again.                                                                                                                                                                                                                                                                  |

System calls get payer-issued OAuth credentials through `POST /oauth/token`.
The reviewer uses the staff login. App endpoints return JSON DTOs. Payer
FHIR failures return `OperationOutcome`. The demo implements FHIR PAS
directly without X12 translation. See the [payer OpenAPI reference](../payer-api/openapi.yaml),
[authentication contract](15-payer-auth.md) and
[ADR 0004](adr/0004-fhir-pas-without-x12.md).

The shared [coverage rules](../payer-api/src/main/resources/coverage-rules.yaml)
drive CRD, DTR and PAS. The payer HAPI validates PAS against the loaded guide
and seeded terminology before storing an authorization. The
[Postman collections](../payer-api/integration-tests/README.md) cover live
CRD, DTR and PAS examples and CDex rejection when no request matches. Use
the cross-app journey for successful attachment delivery.

## Guide versions and gaps

- [CRD 2.2.1](https://hl7.org/fhir/us/davinci-crd/en/foundation.html)
- [DTR 2.2.0](https://hl7.org/fhir/us/davinci-dtr/2.2.0/en/OperationDefinition-questionnaire-package.html)
- [PAS 2.2.1](https://hl7.org/fhir/us/davinci-pas/en/specification.html)
- [CDex 2.1.0](https://hl7.org/fhir/us/davinci-cdex/STU2.1/OperationDefinition-submit-attachment.html)

The [test strategy](16-payer-test-strategy.md#4-known-conformance-gaps)
lists the open discovery, SMART, questionnaire, PAS bundle and subscription
gaps found by Inferno. Every item expression in the DTR forms names a statement
in the form's CQL Library; only the `x-fhir-query` variables that fetch the chart
data are not CQL.
[ADR 0005](adr/0005-prepopulation-fhirpath-first.md)
