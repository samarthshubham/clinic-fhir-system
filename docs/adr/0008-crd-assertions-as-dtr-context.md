# ADR 0008: CRD coverage assertions as the DTR context id

Status: accepted

## Context

DTR `$questionnaire-package` accepts a `context` input: a "Context ID from CRD or CDex" that may decide which Questionnaires come back ([DTR 2.2.0 OperationDefinition](https://hl7.org/fhir/us/davinci-dtr/2.2.0/en/OperationDefinition-questionnaire-package.html)). A request may carry only the Coverage and that id. When the id can't be found, the server returns a 4xx with an OperationOutcome ([spec-130](https://hl7.org/fhir/us/davinci-dtr/2.2.0/en/specification.html)).

The id CRD gives a client is the `coverage-assertion-id` in the `coverage-information` extension ([CRD 2.2.1](https://hl7.org/fhir/us/davinci-crd/StructureDefinition-ext-coverage-information.html)). payer-api derives it from the hook instance and order, and kept nothing behind it.

## Decision

When a CRD hook says documentation is needed, payer-api stores the assertion in the payer HAPI as a `CoverageEligibilityResponse` with purpose `auth-requirements`:

- `identifier`: the `coverage-assertion-id` (system `http://praxishealthplan.example/fhir/identifier/coverage-assertion`)
- `patient`: the member id, `request`: the hook instance
- `insurance.coverage`: the payer Coverage
- `insurance.item`: the order code, `authorizationRequired` and the Questionnaire canonical in `authorizationUrl`

The write runs in the background, like the CRD AuditEvent, and is conditional on the identifier, so a retried hook stores nothing new. `$questionnaire-package` looks the context id up by identifier and returns the named Questionnaire only when the assertion belongs to the request's member.

## Why

- CoverageEligibilityResponse is the FHIR resource for a payer's statement of authorization requirements for a member's coverage. No custom resource or extension is needed.
- Payers keep the coverage decisions they issue; the payer HAPI is where payer-api keeps its data ([ADR 0002](0002-fhir-at-the-payer-boundary.md), [ADR 0003](0003-reuse-hapi-features.md)).
- The member check keeps one provider from opening another member's documentation context.

## Trade-offs

- Only assertions that ask for documentation are stored. A context id for an assertion without documentation gets the same 422 as an unknown id.
- The stored resource is not exposed through Patient Access or provider exports: both allow-list their resource types.
- A DTR request sent in the same instant as the hook could miss the background write. Clients launch DTR after the user sees the card.
