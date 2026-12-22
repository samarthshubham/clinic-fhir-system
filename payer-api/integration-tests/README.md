# Payer API Postman collections

Run the collections against the local development stack after running
`npx nx run seed-demo-data:seed` in `care-platform`. The payer API listens on
port 9095. The HRex collection also reads an installed profile from the local
payer HAPI on port 8081.

| Collection | Example |
|---|---|
| HRex | Discover the IG, retrieve its shared Coverage StructureDefinition, and run `Patient/$member-match` as Northwind Mutual with and without consent before starting the member-scoped export. |
| CRD | Discover the CDS Hooks services and check an MRI order for prior authorization. |
| DTR | Retrieve the seeded glucose monitor questionnaire by canonical URL, start the adaptive home oxygen form and expand its indications. |
| PAS | Submit a sleep study authorization, replay the submission, and inquire using the original Claim identifier. |
| CDex | Verify that an attachment without a matching request gets a FHIR `OperationOutcome`. The cross-app Cypress journey covers delivery against an open request. |
| PDex | Search the seeded member's prior authorization EOBs. |
| ATR | Read the clinic's attribution Group with a provider credential. |
| Plan-Net | Search the public directory for Springfield locations. |
| Formulary | Find the seeded metformin drug by RxNorm code. |
| CARIN Blue Button | Search outpatient claim EOBs in a member's compartment. |
| US Core | Exchange a seeded member grant and read that member's Patient resource. |

Import `payer-local.postman_environment.json` and the collections. Select the
environment and set its local `clientSecret` value to the clinic API
development client secret, and `partnerClientSecret` to the Northwind Mutual
development client secret, and `pasClientSecret` to the `kestrel-pas-client`
development client secret (PAS subscription requests). Use the Collection Runner to send requests in
order. Each authenticated collection requests its own short-lived credential.
Keep issued credentials out of environment and collection exports.

With Newman, supply the configured development client secrets in
`POSTMAN_DEV_CLIENT_SECRET`, `POSTMAN_PARTNER_CLIENT_SECRET` and
`POSTMAN_PAS_CLIENT_SECRET` and run from
this directory.

```bash
for collection in *.postman_collection.json; do
  npx --yes newman@6.2.3 run "$collection" -e payer-local.postman_environment.json \
    --env-var "clientSecret=${POSTMAN_DEV_CLIENT_SECRET:?Set the development client secret}" \
    --env-var "partnerClientSecret=${POSTMAN_PARTNER_CLIENT_SECRET:?Set the partner client secret}" \
    --env-var "pasClientSecret=${POSTMAN_PAS_CLIENT_SECRET:?Set the PAS client secret}" \
    --timeout-request 120000 --reporter-cli-no-console || exit 1
done
```

The request bodies mirror the repository's golden Da Vinci examples. The PAS
collection uses its own synthetic Claim identifier so reruns exercise the
same authorization without duplicating it. The CDex example uses a synthetic
association identifier so it cannot attach a note to a seeded authorization.
