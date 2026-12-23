# ADR 0005: DTR prepopulation with FHIRPath first, CQL later

Status: accepted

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
