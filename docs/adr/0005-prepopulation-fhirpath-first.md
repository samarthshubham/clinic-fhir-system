# ADR 0005: DTR prepopulation with FHIRPath first, CQL later

Status: accepted, updated

## Context

DTR forms are prefilled from the chart. The IG expects CQL Libraries, and evaluating CQL needs a heavy engine (`cqf-fhir-cr`). SDC also allows FHIRPath `initialExpression` and `x-fhir-query` variables, which the HAPI FHIRPath engine we already ship can evaluate.

## Decision

The first version prefills with FHIRPath and `x-fhir-query`, evaluated in clinic-api against the provider HAPI. CQL evaluation is a stretch story (E3-S5) with a parity test against the FHIRPath answers.

## Why

- No new heavy dependency before the end-to-end flow works.
- FHIRPath covers the demo forms (conditions, meds, encounters, dates).

## Trade-offs

- Not full DTR conformance until E3-S5. The Inferno DTR results will show the CQL gap, and we list it.
- The Questionnaires carry both FHIRPath and CQL expressions until then.

## Update: CQL evaluation (E3-S5)

Clinic-api evaluates `text/cql` and `text/cql-identifier` expressions that name a Library statement (`"Library"."Statement"` or just the statement) with `cqf-fhir-cr` 3.11.0, which is built on HAPI FHIR 7.4.0 like clinic-api. The identifier names a statement in a Library the Questionnaire references with `cqf-library`; the Library comes from the `$questionnaire-package` Bundle. The CQL engine reads the patient and the Conditions that the form's `x-fhir-query` variables already fetched, so CQL sees the same minimum-necessary data as FHIRPath. Libraries declare their `dataRequirement`, and a Library that needs another resource type is not evaluated.

The MRI form uses `text/cql`, because `text/cql-identifier` is not in the R4 ExpressionLanguage value set and the payer HAPI rejected it when the form was written (8.12.0; 9.0.0 applies the extensible binding). The MRI form prefills the primary diagnosis and symptom onset from its CQL Library. A parity test compares those answers with the FHIRPath expressions they replaced. The other forms keep FHIRPath.

## Update: live expressions (E9-S14)

Calculated, `enableWhenExpression`, candidate and context expressions and `itemPopulationContext` are evaluated by the same clinic-api evaluators, FHIRPath or CQL, with the answers so far as `%resource`. Save and complete apply them on the server, so a calculated answer or an item disabled by its expression does not depend on the browser. While a form with calculated or `enableWhenExpression` items is edited, the clinician-app posts the answers to `POST /api/service-requests/{id}/documentation/evaluate`, debounced, instead of evaluating FHIRPath in the browser, so there is one evaluator and the chart data never leaves clinic-api. Forms without those expressions make no evaluate calls.

## Update: All Questionnaire expressions in CQL (E9-S30)

DTR 2.2.0 says that when Questionnaires use elements of type Expression to control flow or rendering, all logic SHALL be written in CQL (spec-18), and the Inferno DTR kit checks every Expression on a Questionnaire item. No DTR 2.2.0 text allows FHIRPath for an item expression; FHIRPath is a subset clients must accept (spec-60), not an alternative for servers.

- Every DTR Questionnaire item expression (`initialExpression`, `calculatedExpression`, `candidateExpression`, `enableWhenExpression`, `contextExpression`, item `variable`) uses `text/cql` and names a statement of the form's CQL Library, with compiled ELM in `alternativeExpression` (E9-S15, E9-S19). The FHIRPath variables the MRI and polysomnography forms used become Library statements.
- `x-fhir-query` variables stay at Questionnaire level: they retrieve data (spec-27) and are not flow or rendering logic. They are also what clinic-api fetches, so they keep the data a form reads explicit.
- Expressions over the answers so far (the polysomnography body mass index and the echocardiogram reduced ejection fraction) read the QuestionnaireResponse from an input parameter that the Library declares in `Library.parameter`. Clinic-api passes the answers so far under that name, from the same evaluator for prefill, `POST …/documentation/evaluate`, save and complete. CQL 1.5 has no recursive item search, so the statements read items up to two levels deep, which covers the forms' groups.
- Libraries declare in `dataRequirement` every resource type they retrieve (MedicationStatement, Encounter and DiagnosticReport for the MRI form). Before evaluating a statement, clinic-api reads the types it retrieves from the compiled ELM, following its references. Each type must be declared and fetched by one of the form's `x-fhir-query` variables, otherwise the statement is not evaluated. Clinic-api fetches nothing for CQL beyond the form's own queries (minimum necessary, DTR sec-3). When that query failed, the statement is not evaluated, so an item such as "prior imaging" stays empty rather than answering no.
- The FHIRPath evaluator stays for the `{{}}` parts of `x-fhir-query` and for forms that use FHIRPath. `DtrCqlParityTest` compares the CQL answers with the replaced FHIRPath expressions for the seeded patients.
