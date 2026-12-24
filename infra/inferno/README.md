# Da Vinci Inferno runbook

Run the official payer and server kits locally with Docker Compose and Python 3.10 or later. Use a development stack with synthetic data. The kits make live requests, and PAS can create authorizations.

| Kit               | Suite                             | Kit version | Tested IG |
| ----------------- | --------------------------------- | ----------- | --------- |
| CRD               | CRD Server                        | 0.15.0      | 2.2.1     |
| DTR               | DTR Payer Server                  | 0.18.1      | 2.2.0     |
| PAS               | Da Vinci PAS Server               | 0.16.0      | 2.2.1     |
| PDex              | PDex Payer Server                 | 0.13.3      | 2.0.0     |
| Plan-Net          | Da Vinci Plan-Net Server          | 0.13.4      | 1.1.0     |
| US Drug Formulary | Da Vinci US Drug Formulary Server | 0.13.3      | 2.0.1     |

The [Inferno kit catalog](https://inferno.healthit.gov/test-kits/) lists the available guide editions. The three earlier-edition suites are compatibility evidence. The project continues to validate its published guide versions with the [IG validator](../../docs/16-payer-test-strategy.md#1-test-levels).

## Start the stack and execute the kits

Run these commands from the repository root, using a dedicated Compose project with disposable synthetic data:

```bash
COMPOSE_PROJECT_NAME=clinic-inferno-demo HAPI_PAYER_REINDEX_EXISTING=false PAYER_TOKEN_URL=https://payer-tls/oauth/token CRD_SERVICE_BASE_URL=https://payer-tls SERVER_FORWARD_HEADERS_STRATEGY=native ./dev.sh start
```

In a second terminal:

```bash
(cd care-platform && npx nx run seed-demo-data:seed)
docker compose -p clinic-inferno-kits -f infra/inferno/docker-compose.yml up -d --build
curl --fail --retry 60 --retry-all-errors --retry-delay 3 http://127.0.0.1:4567/api/test_suites -o /dev/null
python3 infra/inferno/run.py
```

The local report directory is `infra/inferno/reports/`. To test a kit individually, run `python3 infra/inferno/run.py dtr`. To change the per-group timeout, pass `--timeout` in seconds. The kits reach the payer at `https://payer-tls` (see [TLS](#tls)), and the Inferno UI is bound to loopback at [port 4567](http://127.0.0.1:4567/). The runner exchanges the development clinic client's credentials through the local payer token endpoint, the PDex member match uses the `northwind-mutual` partner payer client, and the DTR Backend Services group signs in as `kestrel-dtr-client` with the kit's own ES384 key. Set `CLINIC_PAYER_CLIENT_SECRET` or `PAYER_PARTNER_CLIENT_SECRET` if the dev stack uses different secrets. The CRD kit signs each hook call with its own key. The dev profile trusts it as a CDS client by its issuer and JWKS URL under `http://localhost:4567/custom/crd_server_v221`, so Inferno publishes its URLs on loopback and the kit worker shares the Inferno container's network. `CRD_SERVICE_BASE_URL` makes the JWT audience match the URL the kit calls.
Validators initialize on demand and use the named FHIR package cache volume. The Java validator uses IPv4 on the Compose bridge, including for public package registries on Docker Desktop. Increase `INFERNO_VALIDATOR_HEAP` only if the validator exits from heap exhaustion. A cold first validation can need extra time to load published guide packages.

The first PAS Bundle validation after a start can take six to eight minutes, longer than the five minutes a payer client token lives, so a submission signed before it gets 401. Before the PAS groups, the runner therefore runs the approval group once without a token. The validator loads, the payer rejects the submission and stores nothing, and the outcome is discarded. The reported groups then sign in against a warm validator. A warm-up that does not finish within `--timeout` fails the PAS kit.

The nightly selection exercises these official groups with the repository's synthetic data.

| Kit               | Nightly selection                                                                   |
| ----------------- | ----------------------------------------------------------------------------------- |
| CRD               | Discovery, and the order-sign (ES384 and RS384), appointment-book, encounter-start and order-dispatch hooks |
| DTR               | Payer and SMART discovery, Questionnaire operations (the standard order forms, and the adaptive home oxygen form completed through `$next-question`) and `$log-questionnaire-errors` |
| PAS               | Approval and denial scenarios, subscription setup and the pended scenario with a reviewer decision, plus request error handling |
| PDex              | Capability statement, `$member-match` and Patient search/read with a member token   |
| Plan-Net          | Server suite with seeded directory fixture IDs                                      |
| US Drug Formulary | Six automated server groups, from capability discovery through Location tests       |

Open the UI for additional scenario inputs and groups requiring a tester or an external client, including Formulary's visual inspection and attestation. The [test strategy](../../docs/16-payer-test-strategy.md#4-known-conformance-gaps) records guide editions, outcomes and follow-up issues.

The PAS pended scenario runs the Subscription Setup group and then the pended use case in one Inferno session, as the `kestrel-pas-client` development client (set `PAYER_PAS_CLIENT_SECRET` if the dev stack uses a different secret). Subscription Setup ends when the payer's handshake reaches Inferno, and the runner then follows the kit's resume link. Each run submits the pended request under a new Claim and Bundle identifier. While the kit waits for the notification, the runner signs in as the `reviewer` user (`PAYER_REVIEWER_PASSWORD` overrides the dev password), approves the one new pended request through `POST /api/prior-auths/{claimId}/decision`, and the payer notifies the registered endpoint at `http://localhost:4567/`, which resumes the kit.

Stop Inferno after checking its reports:

```bash
docker compose -p clinic-inferno-kits -f infra/inferno/docker-compose.yml down
```

Stop `dev.sh` with Ctrl+C in its terminal.

## TLS

The kits call payer-api through the `payer-tls` proxy, which accepts TLS 1.2 and later and forwards to port 9095 on the Docker host. The one-shot `certs` service creates a local CA and a seven-day server certificate for `payer-tls` in the `payer-certs` volume, and discards the CA key once the certificate is signed. The Inferno containers add that CA to their trust bundle through `SSL_CERT_FILE`, with certificate validation on. The proxy publishes no host port, so only the kit containers can reach it, and no domain, account or secret is involved.

payer-api needs the three variables in the start command above: `PAYER_TOKEN_URL` and `CRD_SERVICE_BASE_URL` are the audiences the kits sign their assertions for, and `SERVER_FORWARD_HEADERS_STRATEGY=native` makes payer-api publish `https` URLs from the proxy's forwarded headers.

The certificates are reused until they have less than a day left, and a running proxy keeps serving the certificate it started with. After the kits have been up for several days, run `docker compose -p clinic-inferno-kits -f infra/inferno/docker-compose.yml down` and start them again. To replace the certificates sooner, also remove the volume with `docker volume rm clinic-inferno-kits_payer-certs`.

## Known failures

[`known-failures.json`](known-failures.json) records each failure the project already knows about, so a run passes while nothing has changed and fails when something has. Each entry names its kit, the run within the kit, the full test ID, the expected result (`fail` or `skip`), the reason and a link to the issue or the [Known conformance gaps](../../docs/16-payer-test-strategy.md#4-known-conformance-gaps). Listed failures stay in the output.

The run name is the test group, followed by the signing algorithm for CRD (`crd_v221_server_order_sign:ES384` and `:RS384` run the same group), and `suite` for Plan-Net, which runs the whole suite. An entry matches one test in one run of one kit. There are no wildcards or group entries.

For each kit the output and `<kit>.json` separate:

| Category     | Meaning                                                                                                   | Fails the run |
| ------------ | --------------------------------------------------------------------------------------------------------- | ------------- |
| `new`        | A failure or error that is not listed, or a listed test with a different failing result                   | yes           |
| `fixed`      | A listed test that passes                                                                                 | yes           |
| `missing`    | A listed test that was not reported, was omitted, or was skipped although listed as `fail`                | yes           |
| `incomplete` | A timed-out or unfinished run, a run that executed no test, a kit with no pass, or an ambiguous test name | yes           |
| `known`      | A listed test with its listed result                                                                      | no            |
| `skipped`    | Every skipped or omitted test, listed or not                                                              | no            |

A failure is `fail`, `error`, `cancel`, `running`, `wait`, or a `skip` of a required test. A skipped optional test and an omitted test are not failures.

When a change fixes a listed test, remove its entry in the same pull request. The CRD appointment-book service response entry stays while the validator checks `ref-1` inside the response logical model without the Appointment's contained resources, and the DTR base Questionnaire must-support entry while the kit and the DTR guide disagree about option XHTML ([known gaps](../../docs/16-payer-test-strategy.md#4-known-conformance-gaps)). Add an entry only with a reason that the docs or an open issue support.

The comparison is tested with `python3 -m unittest discover -s infra/inferno -p 'test_*.py'`.

## Nightly reports

The **Da Vinci conformance** workflow creates a fresh synthetic stack. It uploads the per-kit reports in the `inferno-reports` artifact even when a kit fails. Reports include test IDs, outcome codes and the comparison with the known failures. Requests, answers, credentials and resource contents stay in the transient testing database. The job fails when any kit has a new, fixed or missing result, or is incomplete. Investigate these by kit and test ID locally.
