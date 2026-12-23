#!/usr/bin/env python3
"""Execute the pinned Inferno server kits and report result codes without request data."""

import argparse
import json
import os
import re
import secrets
import time
from datetime import date, timedelta
from pathlib import Path
from urllib.error import HTTPError
from urllib.parse import urlencode
from urllib.request import Request, urlopen

ROOT = Path(__file__).resolve().parents[2]
API = "http://127.0.0.1:4567/api"
LOCAL_PAYER = "http://127.0.0.1:9095"
PAYER = "https://payer-tls"
FHIR = f"{PAYER}/fhir"

SUITES = {
    "pas": "davinci_pas_server_suite_v221",
    "crd": "crd_server_v221",
    "dtr": "dtr_payer_server_v220",
    "pdex": "pdex_payer_server",
    "plan-net": "davinci_plan_net_server_v110",
    "formulary": "davinci_us_drug_formulary_v201",
}


def request(url, data=None, method=None, form=False, token=None):
    if data is not None:
        data = urlencode(data).encode() if form else json.dumps(data).encode()
    headers = {"Content-Type": "application/x-www-form-urlencoded" if form else "application/json"}
    if token:
        headers["Authorization"] = f"Bearer {token}"
    try:
        with urlopen(Request(url, data, headers, method=method), timeout=30) as response:
            body = response.read()
    except HTTPError as error:
        raise RuntimeError(f"Inferno or payer API returned HTTP {error.code}") from None
    return json.loads(body) if body else None


def fixture(path):
    base = ROOT if path.startswith("terminology/") else ROOT / "fixtures/davinci"
    return json.loads((base / path).read_text())


CLIENTS = {
    "clinic-api": ("CLINIC_PAYER_CLIENT_SECRET", "dev-only-clinic-api-client-secret"),
    "northwind-mutual": ("PAYER_PARTNER_CLIENT_SECRET", "dev-only-northwind-mutual-client-secret"),
    "kestrel-pas-client": ("PAYER_PAS_CLIENT_SECRET", "dev-only-kestrel-pas-client-secret"),
}

APPROVAL_GROUP = "pas_server_v221_approval_use_case"
PENDED_GROUP = "pas_server_v221_pended_use_case"
SUBSCRIPTION_SETUP_GROUP = "pas_server_v221_subscription_setup"
PAS_SESSION = "pas-pended"


def payer_token(client="clinic-api", **grant):
    variable, default = CLIENTS[client]
    return request(
        f"{LOCAL_PAYER}/oauth/token",
        {"client_id": client, "client_secret": os.getenv(variable, default), **grant},
        form=True,
    )


def credentials(scope, client="clinic-api"):
    token = payer_token(client, grant_type="client_credentials", scope=scope)
    return json.dumps({"access_token": token["access_token"]})


def pended_queue_ids():
    login = request(
        f"{LOCAL_PAYER}/api/auth/login",
        {"username": "reviewer", "password": os.getenv("PAYER_REVIEWER_PASSWORD", "Reviewer#2026")},
    )
    queue = request(f"{LOCAL_PAYER}/api/prior-auths?status=pended", token=login["accessToken"])
    return login["accessToken"], {item["claimId"] for item in queue["items"]}


def approve_new_pended_request(known):
    token, current = pended_queue_ids()
    submitted = current - known
    if len(submitted) != 1:
        raise LookupError("Expected exactly one new pended request to decide")
    claim_id = submitted.pop()
    request(f"{LOCAL_PAYER}/api/prior-auths/{claim_id}/decision", {"decision": "APPROVE"}, token=token)


def unique_pended_request():
    bundle = fixture("pas/request-polysomnography.json")
    suffix = secrets.token_hex(4).upper()
    bundle["identifier"]["value"] = f"PX-PA-{suffix}"
    for entry in bundle["entry"]:
        if entry["resource"]["resourceType"] == "Claim":
            entry["resource"]["identifier"][0]["value"] = f"PX-PA-{suffix}"
    return bundle


def crd_documentation_context():
    """Signs the golden MRI order through CRD and returns its coverage assertion id and Coverage."""
    order_sign = fixture("crd/order-sign-request.json")
    token = payer_token(grant_type="client_credentials", scope="system/Coverage.r")["access_token"]
    cards = request(f"{LOCAL_PAYER}/cds-services/order-sign-crd", order_sign, token=token)
    information = next(
        extension
        for action in cards["systemActions"]
        for extension in action["resource"].get("extension", [])
        if extension["url"].endswith("/ext-coverage-information")
    )
    assertion_id = next(
        part["valueString"] for part in information["extension"] if part["url"] == "coverage-assertion-id"
    )
    coverage = order_sign["prefetch"]["coverage"]["entry"][0]["resource"]
    return assertion_id, coverage


def adaptive_answers(questionnaire):
    """The QuestionnaireResponse the DTR kit copies its $next-question answers from."""
    response = fixture("dtr/next-question-input.json")["parameter"][0]["resource"]
    response["contained"][0].update(url=questionnaire["url"], version=questionnaire["version"])
    origin = response["item"][0]["item"][0]["answer"][0]["extension"]
    later_sections = {
        "exertional-test": {
            "exertional-oxygen-saturation": {"valueInteger": 84},
            "improves-with-oxygen": {"valueBoolean": True},
        },
        "borderline-result": {
            "dependent-edema": {"valueBoolean": False},
            "cor-pulmonale": {"valueBoolean": True},
            "raised-hematocrit": {"valueBoolean": False},
        },
        "prescription": {"oxygen-flow-rate": {"valueDecimal": 5}, "portable-system": {"valueBoolean": True}},
        "high-flow-test": {
            "high-flow-oxygen-saturation": {"valueInteger": 91},
            "high-flow-test-date": {"valueDate": "2026-12-02"},
        },
        "additional-notes": {"reviewer-notes": {"valueString": "Stationary concentrator ordered for the bedroom"}},
    }
    response["item"] += [
        {
            "linkId": section,
            "item": [
                {"linkId": question, "answer": [{"extension": origin, **value}]}
                for question, value in answers.items()
            ],
        }
        for section, answers in later_sections.items()
    ]
    return response


def directory_ids(resource_type, profile):
    bundle = request(f"{LOCAL_PAYER}/fhir/{resource_type}?_count=200")
    canonical = f"http://hl7.org/fhir/us/davinci-pdex-plan-net/StructureDefinition/plannet-{profile}"
    ids = []
    for entry in bundle.get("entry", []):
        resource = entry["resource"]
        profiles = resource.get("meta", {}).get("profile", [])
        if any(declared.split("|", 1)[0] == canonical for declared in profiles):
            ids.append(resource["id"])
    return ",".join(ids)


def runs(kit):
    match kit:
        case "crd":
            inputs = {"base_url": PAYER, "encryption_method": "ES384", "authentication_required": "no"}
            yield "crd_v221_server_discovery_group", inputs
            # Inferno signs each hook call as its trusted CDS client and sets fhirServer and the access token.
            fhir_authorization = {
                "token_type": "Bearer",
                "scope": "user/Patient.rs user/Coverage.rs user/ServiceRequest.rs",
                "subject": "praxis-health-plan-crd",
            }
            hooks = [
                ("order_sign", "ES384"),
                ("order_sign", "RS384"),
                ("appointment_book", "ES384"),
                ("encounter_start", "ES384"),
                ("order_dispatch", "ES384"),
            ]
            for hook, algorithm in hooks:
                name = hook.replace("_", "-")
                body = {**fixture(f"crd/{name}-request.json"), "fhirAuthorization": fhir_authorization}
                yield f"crd_v221_server_{hook}", {
                    **inputs,
                    "encryption_method": algorithm,
                    "mock_ehr_bundle": '{"resourceType":"Bundle","type":"collection"}',
                    "manual_continuation": "no",
                    f"{hook}_service_ids": f"{name}-crd",
                    f"{hook}_request_bodies": json.dumps([body]),
                }
        case "dtr":
            yield "dtr_payer_v220_discovery", {"url": FHIR}
            yield "dtr_payer_v220_backend_services", {
                "url": FHIR,
                "backend_services_smart_auth_info": json.dumps(
                    {
                        "auth_type": "backend_services",
                        "use_discovery": True,
                        "client_id": "kestrel-dtr-client",
                        "encryption_algorithm": "ES384",
                        "requested_scopes": "system/Questionnaire.r",
                    }
                ),
            }
            package = fixture("dtr/questionnaire-package-input.json")
            parameters = {item["name"]: item for item in package["parameter"]}
            questionnaires = [
                {"name": "questionnaire", "valueCanonical": fixture(f"terminology/questionnaires/questionnaire-{form}.json")["url"]}
                for form in ("continuous-glucose-monitor", "echocardiogram", "mri-lumbar-spine", "polysomnography")
            ]
            assertion_id, crd_coverage = crd_documentation_context()
            adaptive = fixture("terminology/questionnaires/questionnaire-home-oxygen.json")
            requests = [
                {**package, "parameter": [parameters["coverage"], *questionnaires]},
                {**package, "parameter": [parameters["coverage"], parameters["order"]]},
                {
                    **package,
                    "parameter": [
                        {"name": "coverage", "resource": crd_coverage},
                        {"name": "context", "valueString": assertion_id},
                    ],
                },
                {
                    **package,
                    "parameter": [parameters["coverage"], {"name": "questionnaire", "valueCanonical": adaptive["url"]}],
                },
            ]
            unknown = fixture("dtr/questionnaire-package-input.json")
            unknown["parameter"][0]["resource"]["identifier"][0]["value"] = "PHP-00000"
            unknown["parameter"][0]["resource"]["subscriberId"] = "PHP-00000"
            invalid_response = fixture("dtr/qr-mri-completed.json")
            invalid_response["item"] = []
            yield "dtr_payer_server_v220_questionnaire_operations", {
                "url": FHIR,
                "request_mode": "manual_mode",
                "questionnaire_package_request_parameters": json.dumps(requests),
                "questionnaire_response_templates": json.dumps([adaptive_answers(adaptive)]),
                "source_data_error_request": json.dumps(unknown),
                "invalid_questionnaire_response": json.dumps(invalid_response),
                "backend_services_smart_auth_info": credentials("system/Questionnaire.r"),
            }
            yield "dtr_payer_v220_log_questionnaire_error_support", {
                "url": FHIR,
                "questionnaire_canonical": fixture("terminology/questionnaires/questionnaire-continuous-glucose-monitor.json")["url"],
                "backend_services_smart_auth_info": credentials("system/Questionnaire.r"),
            }
        case "pas":
            for verdict, path in (("approval", "request-cgm.json"), ("denial", "request-mri.json")):
                yield f"pas_server_v221_{verdict}_use_case", {
                    "server_endpoint": FHIR,
                    "smart_credentials": credentials("system/Claim.c system/Claim.r"),
                    "access_token": secrets.token_urlsafe(24),
                    f"{verdict}_pa_submit_request_payload": json.dumps(fixture(f"pas/{path}")),
                }
            pas_client = credentials(
                "system/Claim.c system/Claim.r system/Subscription.crud", "kestrel-pas-client"
            )
            notification_token = secrets.token_urlsafe(24)
            shared = {"server_endpoint": FHIR, "smart_credentials": pas_client, "access_token": notification_token}
            yield SUBSCRIPTION_SETUP_GROUP, {
                **shared,
                "subscription_resource": json.dumps(fixture("pas/subscription-pended.json")),
            }, PAS_SESSION
            yield PENDED_GROUP, {
                **shared,
                "pended_pa_submit_request_payload": json.dumps(unique_pended_request()),
            }, PAS_SESSION
            yield "pas_v221_error_group", {
                "server_endpoint": FHIR,
                "smart_credentials": credentials("system/Claim.c system/Claim.r"),
            }
        case "pdex":
            member_match = fixture("pdex/member-match-in.json")
            consent = next(i["resource"] for i in member_match["parameter"] if i["name"] == "Consent")
            consent["provision"]["period"] = {
                "start": (date.today() - timedelta(days=30)).isoformat(),
                "end": (date.today() + timedelta(days=150)).isoformat(),
            }
            coverage_to_link = next(i["resource"] for i in member_match["parameter"] if i["name"] == "CoverageToLink")
            # HRex 1.0.0, which the kit tests, does not mark these must-support; HRex 1.2.0 requires relationship.
            for element in ("relationship", "period"):
                del coverage_to_link[element]
            yield "pdex_fhir_api_coverage-capability_statement", {"url": FHIR}
            yield "pdex_workflow_member_match", {
                "url": FHIR,
                "member_match_request": json.dumps(member_match),
                "smart_auth_info": credentials("system/Patient.r", "northwind-mutual"),
            }
            parameters = {item["name"]: item["resource"] for item in member_match["parameter"]}
            token = payer_token(
                grant_type="urn:praxis:oauth:grant-type:member-access",
                member_id=parameters["CoverageToMatch"]["subscriberId"],
                birth_date=parameters["MemberPatient"]["birthDate"],
            )
            yield "pdex_fhir_api_coverage-patient", {
                "url": FHIR,
                "patient_ids": token["patient"],
                "smart_auth_info": json.dumps({"access_token": token["access_token"]}),
            }
        case "plan-net":
            profiles = {
                "endpoint": ["endpoint"],
                "org_affil": ["organization-affiliation"],
                "practitioner_role": ["practitioner-role-aisha", "practitioner-role-anika"],
                "practitioner": ["practitioner", "practitioner-clinician"],
                "healthcare_service": ["healthcare-service"],
                "location": ["location-clinic", "location-illinois"],
                "network": ["organization-network"],
            }
            yield None, {
                "url": FHIR,
                "no_param_search": "false",
                "max_instances": "200",
                "max_pages": "20",
                "davinci_plan_net_v110_insurance_plan_no_params_search_test_ids": directory_ids(
                    "InsurancePlan", "InsurancePlan"
                ),
                "davinci_plan_net_v110_organization_no_params_search_test_ids": directory_ids(
                    "Organization", "Organization"
                ),
                **{
                    f"davinci_plan_net_v110_{profile}_no_params_search_test_ids": ",".join(
                        fixture(f"plan-net/{name}.json")["id"] for name in names
                    )
                    for profile, names in profiles.items()
                },
            }
        case "formulary":
            for group in (
                "capability_statement",
                "payer_insurance_plan",
                "formulary",
                "basic",
                "medication_knowledge",
            ):
                yield f"usdf_v201_{group}", {"url": FHIR}
            yield "usdf_v201_location", {"url": FHIR, "input_ids": "state-of-illinois"}


def groups(tree):
    for group in tree.get("test_groups", []):
        yield group
        yield from groups(group)


def resume_after_handshake(run_url):
    waiting = next((row for row in request(f"{run_url}/results") if row["result"] == "wait"), None)
    if waiting is None or not any(item.get("direction") == "incoming" for item in waiting.get("requests", [])):
        return False
    resume_url = re.search(r"\((http://localhost:4567/\S+/resume_pass\?token=[^)]+)\)", waiting["result_message"])
    if resume_url is None:
        raise LookupError("The handshake wait has no resume link")
    with urlopen(resume_url.group(1).replace("localhost", "127.0.0.1", 1), timeout=30):
        return True


def run_case(suite, group, inputs, deadline, sessions, session_key=None):
    tree = request(f"{API}/test_suites/{suite}")
    target = {"test_suite_id": suite}
    if group:
        selected = next((item for item in groups(tree) if item["id"].endswith(f"-{group}")), None)
        if selected is None:
            raise LookupError(f"Test group {group} is missing from suite {suite}")
        target = {"test_group_id": selected["id"]}
    if session_key is None or session_key not in sessions:
        sessions[session_key] = request(f"{API}/test_sessions", {"test_suite_id": suite})
    session = sessions[session_key]
    known = pended_queue_ids()[1] if group == PENDED_GROUP else None
    run = request(
        f"{API}/test_runs",
        {
            "test_session_id": session["id"],
            **target,
            "inputs": [{"name": name, "value": value} for name, value in inputs.items()],
        },
    )
    run_url = f"{API}/test_runs/{run['id']}"
    end = time.monotonic() + deadline
    decided = False
    resumed = False
    while run["status"] != "done" and time.monotonic() < end:
        time.sleep(3)
        run = request(run_url)
        if known is not None and not decided and run["status"] == "waiting":
            approve_new_pended_request(known)
            decided = True
        if group == SUBSCRIPTION_SETUP_GROUP and not resumed and run["status"] == "waiting":
            resumed = resume_after_handshake(run_url)
    if run["status"] != "done":
        request(run_url, method="DELETE")
    results = request(f"{run_url}/results")
    # Inputs, outputs, diagnostics and HTTP messages may contain bearer tokens or patient data.
    cases = [
        {
            **{key: row[key] for key in ("test_id", "test_group_id", "test_suite_id", "result", "optional") if key in row},
            "http_statuses": [item["status"] for item in row.get("requests", []) if "status" in item],
        }
        for row in results
    ]
    tests = [row for row in cases if "test_id" in row]
    failed = any(
        row["result"] in {"fail", "error", "cancel", "running", "wait"}
        or (row["result"] == "skip" and not row.get("optional", False))
        for row in tests
    )
    return {
        "group": group,
        "session_id": session["id"],
        "run_id": run["id"],
        "status": run["status"],
        "passed": run["status"] == "done" and any(row["result"] == "pass" for row in tests) and not failed,
        "results": cases,
    }


def warm_pas_validator(suite, deadline):
    """Loads a cold validator, which can outlast a payer token, with a submission the payer rejects for having none."""
    inputs = {"server_endpoint": FHIR, "approval_pa_submit_request_payload": json.dumps(fixture("pas/request-cgm.json"))}
    if run_case(suite, APPROVAL_GROUP, inputs, deadline, {})["status"] != "done":
        raise RuntimeError("The PAS validator warm-up did not finish")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("kits", nargs="*", metavar="KIT", help=f"Select {', '.join(SUITES)} (default: all)")
    parser.add_argument("--output", type=Path, default=ROOT / "infra/inferno/reports")
    parser.add_argument("--timeout", type=int, default=660, help="Seconds allowed for each Inferno test run")
    args = parser.parse_args()
    for kit in args.kits:
        if kit not in SUITES:
            parser.error(f"unknown kit: {kit}")
    if args.timeout < 1:
        parser.error("--timeout must be positive")
    args.output.mkdir(parents=True, exist_ok=True)
    passed = True
    for kit in args.kits or SUITES:
        suite = SUITES[kit]
        records = []
        try:
            if kit == "pas":
                warm_pas_validator(suite, args.timeout)
            sessions = {}
            for group, inputs, *session_key in runs(kit):
                try:
                    records.append(run_case(suite, group, inputs, args.timeout, sessions, *session_key))
                except (OSError, LookupError, RuntimeError, ValueError) as error:
                    records.append({"group": group, "status": type(error).__name__, "passed": False})
        except (OSError, LookupError, RuntimeError, ValueError) as error:
            records.append({"status": type(error).__name__, "passed": False})
        ok = bool(records) and all(record["passed"] for record in records)
        passed &= ok
        report = {"suite": suite, "passed": ok, "runs": records}
        (args.output / f"{kit}.json").write_text(json.dumps(report, indent=2) + "\n")
        print(f"{kit}: {'passed' if ok else 'failed or incomplete'}", flush=True)
    return 0 if passed else 1


if __name__ == "__main__":
    raise SystemExit(main())
