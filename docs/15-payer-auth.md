# payer-api authentication and scopes

How payer-api decides who is calling and what they may do. The decision is [ADR 0006](adr/0006-payer-auth.md); the JWT and RBAC parts copy clinic-api ([10-auth.md](10-auth.md)), so this page covers what is different.

## 1. Three kinds of callers

| Caller | Gets a token from | Token carries | Used on |
|---|---|---|---|
| Payer staff (payer-app) | `POST /api/auth/login`, `POST /api/auth/refresh` | `roles` (`UM_REVIEWER`, `PAYER_ADMIN`) | `/api/**` JSON endpoints |
| Systems (clinic-api, another payer) | `POST /oauth/token`, `grant_type=client_credentials` | `scope` with SMART v2 system scopes, `client_id` | `/fhir/**` interop, `POST /cds-services/*` CRD hooks |
| Trusted CDS clients (an EHR) | its own signed JWT, one per hook call | `iss`, the service URL as `aud`, `exp`, `jti` | `POST /cds-services/*` CRD hooks only |
| Members (through clinic-api) | `POST /oauth/token`, payer-specific member grant | `scope=patient/*.rs`, `patient` claim | `/fhir/**` interop, own compartment only |

Staff, system and member tokens are HS256 JWTs signed with `payer.auth.jwt-secret` (env `PAYER_JWT_SECRET`, at least 32 bytes), issuer `payer-api`, `token_type=access`. Staff refresh tokens have `token_type=refresh` and are rejected as bearer tokens, as in clinic-api.

## 2. Staff: roles → permissions

Same pattern as clinic-api: `AuthProperties.users` holds the BCrypt hash and role, `RolePermissions` maps roles to permissions on every request, and endpoints will check a permission with `@PreAuthorize`.

| Permission | `UM_REVIEWER` | `PAYER_ADMIN` |
|---|---|---|
| `member:read` | ✓ | ✓ |
| `priorauth:read` | ✓ | ✓ |
| `priorauth:decide` | ✓ | |

Only reviewers decide prior auths (roadmap E4). Login returns `{accessToken, refreshToken, tokenType, expiresIn, user}`, the shape `libs/auth` already reads. Errors are `{ "status", "message" }`.

## 3. Systems: `POST /oauth/token`

SMART Backend Services. A client authenticates with a client secret or, when it is registered with public keys, with a signed JWT assertion (`private_key_jwt`, [SMART asymmetric client authentication](https://hl7.org/fhir/smart-app-launch/STU2/client-confidential-asymmetric.html)).

```bash
curl -s -u 'clinic-api:dev-only-clinic-api-client-secret' \
  -d grant_type=client_credentials -d 'scope=system/Claim.c system/Questionnaire.r' \
  localhost:9095/oauth/token
```

```json
{"access_token":"eyJ…","token_type":"bearer","expires_in":300,"scope":"system/Claim.c system/Questionnaire.r"}
```

- A secret client authenticates with HTTP Basic (`client_secret_basic`) or with `client_id` and `client_secret` form fields (`client_secret_post`), not both.
- An asymmetric client sends `client_assertion_type=urn:ietf:params:oauth:client-assertion-type:jwt-bearer` and `client_assertion`, and no secret. The JWT is signed with ES384 or RS384 and has `typ` `JWT` and a `kid` that matches exactly one registered key. `iss` and `sub` are the client ID, `aud` is exactly the configured `payer.auth.token-url` (env `PAYER_TOKEN_URL`), never a URL built from the request's `Host` header, and `exp` is in the future but no more than 5 minutes ahead. Each `jti` is accepted once per client until its `exp`. A `jku` header must equal the registered JWKS URL. Any failure is `invalid_client`.
- `scope` is optional. Without it the client gets every scope it is registered for; asking for an unregistered scope fails with `invalid_scope`.
- Tokens live 5 minutes (`payer.auth.client-token-ttl`), as SMART Backend Services recommends. There is no refresh token; the client asks again.
- Responses carry `Cache-Control: no-store` and `Pragma: no-cache`.
- Errors use the OAuth2 shape, not `{status, message}`: `{"error":"invalid_client","error_description":"…"}` with 401 and `WWW-Authenticate: Basic`, or 400 with `invalid_request`, `unsupported_grant_type` or `invalid_scope`.

Clients are registered in `payer.auth.clients` with their allowed scopes and exactly one of `client-secret-hash` (BCrypt), `jwks` (the client's public JWK Set as JSON) or `jwks-uri` (the client's JWK Set URL). Keys are fetched only from the registered `jwks-uri`, on each assertion and without caching, so a key rotation applies at once. Startup fails if a registered scope is not a SMART v2 system scope, or if a `jwks` is unreadable or holds a private key.

## 4. Members: `patient/*.rs` and the `patient` claim

clinic-api calls `POST /oauth/token` with `grant_type=urn:praxis:oauth:grant-type:member-access`, `member_id`, and `birth_date` (YYYY-MM-DD). The grant uses the same confidential client authentication as the system grant and requires `member-access: true` on that client registration. It always returns a short-lived `scope=patient/*.rs` token with the matched payer Patient id. Unknown, ambiguous and mismatched member records return the same `invalid_grant` error. Keep this grant registration limited to clients trusted to verify which patient is signing in.

clinic-api derives the member ID from the signed-in patient's chart coverage for this payer and uses the birth date from that patient's chart. It exchanges during each insurance request and uses the resulting member token for payer FHIR searches. The browser receives only the insurance summaries from clinic-api.

## 5. The interop server: `ScopeInterceptor`

`/fhir/**` has its own Spring Security filter chain. It decodes a bearer token if one is sent (a bad one gets a 401 `OperationOutcome` from `FhirSecurityErrorHandler`), lets every request through to HAPI, and the `ScopeInterceptor` on the `RestfulServer` makes the decision.

`ScopeInterceptor` extends HAPI's `AuthorizationInterceptor` ([ADR 0003](adr/0003-reuse-hapi-features.md): reuse HAPI rather than build), turning the token's scopes into HAPI rules for each request:

| Token | Rules |
|---|---|
| none | `metadata` only; anything else is 401 `OperationOutcome` |
| staff (no `scope`) | `metadata` only, so 403 |
| `system/X.c` | create X |
| `system/X.r` | read and vread X |
| `system/X.s` | search X |
| `system/X.u` / `.d` | update or patch X / delete X |
| `system/*.…` | the same on every type |
| `patient/X.r` or `patient/X.s` + `patient` claim | read or search X in the member’s Patient compartment |
| extended operation | only if an `OperationScope` bean declares it, e.g. `new OperationScope("$submit", "Claim", CREATE)`; a `systemOnly` one (`new OperationScope(…, true)`) never for member tokens; `scopeType` names another type when the scope is not for the type the operation is called on (`ValueSet/$expand` needs `system/Questionnaire.r`) |

- Anything without a rule is denied: 403 with an `OperationOutcome` (NFR-SEC-1).
- Compartment checks are HAPI's. A member reading `Patient/B` or a `Claim` whose patient is B gets 403, including resources inside search results and the top-level resources of an operation response (NFR-SEC-2).
- HAPI does not check resources nested deeper in an operation response, such as the Bundles inside the `Parameters` that `$questionnaire-package` returns. An operation whose response nests resources is declared `systemOnly`, so member tokens get 403 for it. `$questionnaire-package`, `$next-question`, `ValueSet/$expand` and `$log-questionnaire-errors` (`system/Questionnaire.r`), `Claim/$submit` (`system/Claim.c`) and `Claim/$inquire` (`system/Claim.r`) are such operations: clinic-api calls them with its system token.
- `patient/` scopes count only with a `patient` claim, and `system/` scopes only without one.
- Batch and transaction Bundles get no rules and are denied, because the per-request `r`/`s`/`u` gating can't see the entries inside a Bundle.
- SMART scopes say nothing about operations, so an operation needs an `OperationScope` naming the resource type and permission it requires. Operations without one are denied, so a new operation is closed until its story opens it.
- `GET /fhir/metadata` stays public. Its `rest.security` lists the `SMART-on-FHIR` service. It has no `oauth-uris` extension: SMART 2 deprecates that extension and requires an `authorize` URL in it, and payer-api has no authorization endpoint. Discovery is at `/fhir/.well-known/smart-configuration`: the token endpoint, the `client_credentials` grant, `client_secret_basic`, `client_secret_post` and `private_key_jwt` with ES384 and RS384, and the symmetric and asymmetric client capabilities. It has no `authorization_endpoint`, which [SMART 2.2](https://hl7.org/fhir/smart-app-launch/STU2.2/conformance.html) requires only with `launch-ehr` or `launch-standalone`.

Later stories register their providers as Spring beans (`IResourceProvider`) and declare an `OperationScope` per operation; `RestfulServerConfig` picks both up.

### Provider Access

A Provider Access registration under `payer.provider-access.clients` maps an
OAuth client ID to its permitted `organization-id` and `group-id`. The scoped
client needs `system/Group.r` for Group reads and export operations and
`system/Group.s` for Group searches. Request `system/Group.rs` for both, along
with read scopes for each resource type in the export. For example,
`system/Group.rs system/Patient.r system/ExplanationOfBenefit.r` allows patient
and claims downloads for the registered attribution list.

The dev registration binds `clinic-api` to the seeded Praxis Clinic list. A
deployment supplies its own client registration and keeps the backing HAPI
store internal. The bearer at each polling and file URL must identify the same
provider client and still authorize the exported resource types.

### Payer-to-Payer

A partner payer is an OAuth client plus a registration under
`payer.payer-to-payer.clients` that maps the client ID to the payer
identifier (`payer-identifier-system`, `payer-identifier`) its member consents
name as recipient. `Patient/$member-match` and the `Patient/$export`,
`$export-status` and `$export-file` operations need `system/Patient.r`, and
the payer-api rejects every client without a registration with 403, including
clinic-api. The export also needs read scope for each exported type.
Patient-access reads and searches still require a member token, so these
system scopes give the partner no REST access to member records.

The dev registration binds `northwind-mutual` / `dev-only-northwind-mutual-client-secret`
(hash replaceable with `PAYER_NORTHWIND_MUTUAL_CLIENT_SECRET_HASH`) to
Northwind Mutual (`http://northwind-mutual.example/fhir/identifier/payer-id|NWM01`).
The export contains only members whose stored consent names that payer, and
the payer rechecks the consent at every poll and download.

### CDS Hooks

`/cds-services/**` has its own filter chain, with the same `OperationOutcome` errors as `/fhir/**` (`FhirSecurityErrorHandler`):

- `GET /cds-services` (discovery) is public.
- `POST /cds-services/{id}` accepts either of two bearers (`CdsClientAuthentication` picks the route by the token's `iss`):
  - a payer system token whose scopes grant `Coverage` read (`system/Coverage.r`, or `system/*.r`). A staff token, a member token or a system token without that scope gets 403 (`SystemScopeAuthorization`);
  - a [CDS Hooks client JWT](https://cds-hooks.hl7.org/2.0/#trusting-cds-clients) from a client registered in `payer.crd.trusted-clients` with its `issuer` and `jwks-uri`. `SignedJwtVerifier` checks it like a client assertion: ES384 or RS384 only (never `none` or a symmetric algorithm), a `kid` that matches exactly one key from the registered JWKS URL, a valid signature, `aud` exactly the called service URL under `payer.crd.service-base-url` (env `CRD_SERVICE_BASE_URL`, never the request's `Host`), `exp` in the future and at most 5 minutes ahead, and a `jti` not used before by that issuer. `sub` is not checked; CDS Hooks 2.0 does not define it.
- Keys come only from the registered `jwks-uri`, fetched on each call. A `jku` header that differs from it is rejected, and `jku` or `x5u` URLs in a token are never fetched.
- No token or an invalid one gets 401 with `WWW-Authenticate: Bearer error="invalid_token"`; the rejection reason is logged with the registered issuer, not returned. A trusted client JWT authenticates only on `/cds-services/**`: the `/fhir/**` and `/api/**` chains accept payer tokens only.
- Accepted calls are audited with the client's issuer as the agent.

Decision: trusted clients and the audience base URL are configuration, not a registration endpoint, because CDS Hooks 2.0 leaves client registration out of band and asks services to allow-list `iss` and `jku`.

## 6. Configuration and secrets

| What | Base `application.yaml` | `application-dev.yaml` (`./mvnw spring-boot:run` only) |
|---|---|---|
| `payer.auth.jwt-secret` | `${PAYER_JWT_SECRET:}`, so startup fails without it | dev default |
| `payer.auth.token-url` | `${PAYER_TOKEN_URL:}`, so startup fails without it; the token URL that discovery publishes and client assertions must name as `aud` | `http://localhost:9095/oauth/token` |
| `payer.auth.users` | none | `reviewer` / `Reviewer#2026` (`UM_REVIEWER`), `payeradmin` / `PayerAdmin#2026` (`PAYER_ADMIN`) |
| `payer.auth.clients` | none | `clinic-api` / `dev-only-clinic-api-client-secret` with `system/Claim.c`, `system/Claim.r`, `system/Coverage.r` (CRD hooks), `system/Questionnaire.r`; member grant enabled; the hash can be replaced with `PAYER_CLINIC_API_CLIENT_SECRET_HASH`. `northwind-mutual` / `dev-only-northwind-mutual-client-secret` with `system/Patient.r` and the PDex read scopes. `kestrel-pas-client` / `dev-only-kestrel-pas-client-secret` with `system/Claim.c`, `system/Claim.r` and `system/Subscription.crud`, registered under `payer.pas-subscriptions` for the organization `http://hl7.org/fhir/sid/us-npi|1987654328` and the endpoint prefix `http://localhost:4567/`; the hash can be replaced with `PAYER_KESTREL_PAS_CLIENT_SECRET_HASH`. `kestrel-dtr-client` with `system/Questionnaire.r` and the public ES384 and RS384 keys of the Inferno SMART test kit, so the DTR kit's Backend Services group can sign in |
| `payer.payer-to-payer.clients` | none | `northwind-mutual` → Northwind Mutual's payer identifier `NWM01` |
| `payer.crd.service-base-url` | `${CRD_SERVICE_BASE_URL:}`; required once a trusted CDS client is registered | `http://localhost:9095`; the Inferno runbook sets `https://payer-tls`, the URL the kit calls |
| `payer.crd.trusted-clients` | none | the Inferno CRD kit: issuer `http://localhost:4567/custom/crd_server_v221`, JWKS `http://localhost:4567/custom/crd_server_v221/jwks.json` |

`/actuator/health`, `/actuator/info` and `/actuator/prometheus` are public, like clinic-api. Nothing logs tokens, secrets or member data (NFR-SEC-6).

## 7. Where it's tested

| Test | Proves |
|---|---|
| `SmartScopeTest`, `RolePermissionsTest`, `JwtConfigTest`, `AuthProfilesTest` | scope parsing, the permission map, roles → authorities, no demo accounts outside dev |
| `TokenServiceTest`, `AuthServiceTest`, `ClientCredentialsServiceTest` | staff, system and member token claims; login and refresh; client and scope checks |
| `AuthControllerTest`, `OAuthTokenControllerTest`, `SecurityConfigTest` | the JSON and OAuth2 error shapes, Basic, form and assertion client auth, 401s |
| `SignedJwtVerifierTest`, `SmartBackendServicesInteropTest` | assertion checks (key, `kid`, `jku`, `typ`, `alg`, `iss`/`sub`, exact `aud`, `exp`, `jti` replay); over real HTTP: discovery lists only implemented methods, ES384 and RS384 assertions get tokens, replays get 401 |
| `ScopeInterceptorInteropTest` | over real HTTP: a wrong scope gets 403, member A reading member B gets 403, 401s are `OperationOutcome`s, metadata advertises SMART |
| `CdsHooksInteropTest` | public discovery; hook calls without a token (401), without `system/Coverage.r` or with a member token (403), as `OperationOutcome`s |
| `TrustedCdsClientInteropTest`, `CrdPropertiesTest` | over real HTTP: ES384 and RS384 client JWTs and the SMART token both get the golden order-sign response; 401 for another key, HS256, another service's or the request host's `aud`, a past, missing or distant `exp`, a replayed or missing `jti`, an unregistered issuer and a foreign `jku` (never fetched); the client JWT opens neither `/fhir` nor `/api`; registration checks |
| `AuthorizationMatrixTest` | every JSON endpoint and interop operation × anonymous, both staff roles, clinic-api, a system reader and two members |
| `QuestionnairePackageInteropTest` | `$questionnaire-package` and `$log-questionnaire-errors` over real HTTP: the golden package for clinic-api, a context-only request, 422 for an unknown member, 400s for bad input, 403 for a member token |
| `AdaptiveFormInteropTest` | `$next-question` and `ValueSet/$expand` over real HTTP: 200 with `system/Questionnaire.r`, 404 for an unknown Questionnaire or ValueSet, 400 for invalid answers, 403 for a member token or another scope, 401 without a token |
| `PayerToPayerInteropTest`, `MemberMatchServiceTest` | `Patient/$member-match` over real HTTP: the golden match for the registered partner, 422 without consent or with a consent that cannot be complied with, 403 for clinic-api and member tokens; the export holds only consented members and drops restricted resources under a `#regular` consent |
| `ClaimSubmitInteropTest` | `Claim/$submit` over real HTTP: the golden PAS responses for clinic-api, idempotent resubmits, 422 `OperationOutcome` for an invalid bundle, 403 for a member token |

The interop rows use test-only providers (`support/TestInteropProviders`) until real ones exist. Each story that adds an endpoint or operation adds its row.
