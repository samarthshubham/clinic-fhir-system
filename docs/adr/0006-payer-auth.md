# ADR 0006: Payer authentication and scopes

Status: accepted

## Context

payer-api has three kinds of callers: payer staff (reviewers) using payer-app, systems (clinic-api, another payer) and members (through patient-app). The Da Vinci IGs expect SMART on FHIR scopes; HRex recommends UDAP for B2B trust.

## Decision

- **Staff:** username and password login with JWTs and role → permission RBAC, the same pattern as clinic-api (`UM_REVIEWER`, `PAYER_ADMIN`).
- **Systems:** OAuth2 `client_credentials` at `POST /oauth/token` for registered clients, issuing SMART v2 system scopes (`system/Claim.c`, `system/Questionnaire.r`, …). A UDAP-style signed JWT client assertion is a stretch goal.
- **Members:** tokens with `patient/*.rs` scopes and a `patient` claim. For My insurance, clinic-api acts as a trusted confidential client under a payer-specific [OAuth extension grant](https://www.rfc-editor.org/rfc/rfc6749#section-4.5). The payer explicitly registers which clients can use this grant. clinic-api authorizes the signed-in patient, derives the member ID from that patient's chart coverage for this payer, and sends it with the patient's birth date. The payer requires a unique identifier match and the same birth date before issuing a member token.
- A `RestfulServer` interceptor checks the scope of every interop operation and keeps members inside their compartment.

## Why

- It matches the scope model the IGs and Inferno test against, without running a separate identity provider.
- It reuses the JWT code and patterns we already have and test.

## Trade-offs

- payer-api is its own authorization server, which a real payer would not be. Swapping in a real IdP later means changing token issuance only, not the scope checks.
- No dynamic client registration. The member grant relies on the registered clinic to authenticate the patient and bind them to their chart. Its credentials stay on the server. The grant does not support browser clients or third-party SMART sign-in.
