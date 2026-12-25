# Provider directory and drug formulary

Payer-api publishes curated Plan-Net and US Drug Formulary resources on
port 9095 under `/fhir`. Inspect `GET /fhir/metadata` for types, profiles,
supported searches and allowed inclusions. These public queries need no
credential or member identifier. The payer uses FHIR profiles to constrain
which records, including search inclusions, it can publish.

## Plan-Net directory

The seed publishes provider organizations, networks, practitioner roles and
practice locations. It links plan networks to the Praxis InsurancePlan
records. Praxis Health Group is the parent (`partOf`) of the health plan,
the clinic and the network, and the clinic's practice location is part of
the clinic-managed Praxis Example Avenue Campus. The payer and clinic apps display provider names, specialties,
practice locations, addresses and organizations from the catalog.
[Plan-Net 1.2.0](https://hl7.org/fhir/us/davinci-pdex-plan-net/STU1.2/)

FHIR R4 lets the `address` search parameter match `address.text`, but the
payer HAPI indexes only the address parts. The directory seed therefore
replaces the `Organization-address` SearchParameter with one that also indexes
the text, and writes it before the Organizations. Written after the IG
packages, it takes precedence over `us-core-organization-address`, which covers
the same parameter. Practitioner and
PractitionerRole qualification issuers are fictional licensing and specialty
boards published as directory Organizations of type `bus`.

- Payer reviewer or administrator on port 4400. Open **Directory** and search
  by specialty or Springfield. The app calls staff-only
  `GET /api/directory?specialty=&city=` on payer-api.
- Clinician on port 4200. Open a chart with active Praxis coverage, then use
  **Find in-network provider** in the care panel. Clinic-api identifies the
  active plan and searches its networks using the public catalog. The chart identifier
  stays in clinic-api.

```bash
curl --fail --get -H 'Accept: application/fhir+json' \
  --data-urlencode 'address-city=Springfield' \
  'http://localhost:9095/fhir/Location'
```

The result is a FHIR searchset Bundle with published locations. Plan-Net
also exposes reads and versioned reads of published resources. The
[Plan-Net Postman collection](../payer-api/integration-tests/README.md)
uses the same seeded query.

## Drug formulary

The seeded Praxis Gold PPO InsurancePlan links to its published formulary.
A FormularyItem (`Basic`) connects the formulary and the FormularyDrug
(`MedicationKnowledge`). Tier, authorization and quantity limits are
properties of the item for that formulary. The payer HAPI expands RxNorm
term-type value sets using the seeded terminology and its persistent index.
[US Drug Formulary 2.1.0](https://hl7.org/fhir/us/davinci-drug-formulary/STU2.1/)

```bash
curl --fail --get -H 'Accept: application/fhir+json' \
  --data-urlencode 'code=http://www.nlm.nih.gov/research/umls/rxnorm|861004' \
  'http://localhost:9095/fhir/MedicationKnowledge'
```

This is the seeded metformin example from the
[Formulary Postman collection](../payer-api/integration-tests/README.md).
Open the medication dialog on a chart with current Gold PPO coverage to
look up metformin for that plan. The clinician app calls clinic-api's
`GET /api/formulary?patientId=&drugName=`. Clinic-api resolves the local
coverage and sends only public plan and drug search terms to payer-api.
The UI shows the tier, prior authorization requirement and quantity limit
when the matching FormularyItem supplies them.

The [test strategy](16-payer-test-strategy.md#4-known-conformance-gaps)
records findings from the earlier Plan-Net and Formulary Inferno kits.
The [payer OpenAPI reference](../payer-api/openapi.yaml) covers the HTTP
surface and links to the published resource contracts.
