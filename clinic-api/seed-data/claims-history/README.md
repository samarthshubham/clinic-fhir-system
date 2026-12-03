# Synthea claims history source

These eight collection bundles each contain excerpts from a different synthetic patient export. Each retains a Claim, its ExplanationOfBenefit and a Condition for the diagnosis. The source ids preserve the original links. Amounts, service labels and dates come from the export. The excerpts omit patient demographics and unrelated clinical data.

The source is [Synthea v4.0.0](https://github.com/synthetichealth/synthea/releases/tag/v4.0.0). The jar SHA-256 is `ed43c20ad40ba5c3bc724503a5af032715fe3c491620b766148e7c2361e6ecc1`.

```bash
java -jar synthea-with-dependencies.jar -s 34012 -p 40 -r 20260101 \
  --exporter.fhir.export=true --exporter.baseDirectory=./exports Massachusetts
```

The payer seed reads these excerpts when it builds [CARIN outpatient institutional EOBs](https://hl7.org/fhir/us/carin-bb/STU2.2/StructureDefinition-C4BB-ExplanationOfBenefit-Outpatient-Institutional.html). Each EOB names the actual payer member, payer Coverage and payer organization, and the demo clinic published in Plan-Net. Service dates retain the source timeline and shift to an offset within the member's original coverage period. The seed uses the most specific diagnosis in the selected episode and converts it to the [ICD-10-CM](https://www.cms.gov/medicare/coding-billing/ICD-10-codes) required by the profile. It preserves service labels and uses the profile's `not-applicable` code for lines without a supported billing procedure code. It rounds the exported payment to USD cents.
