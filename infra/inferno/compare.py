"""Compares the Inferno results of one kit with its known failures."""

import json
from collections import Counter

FAILING = {"fail", "error", "cancel", "running", "wait"}
UNFINISHED = {"cancel", "running", "wait"}
LISTABLE = {"fail", "skip"}
ENTRY_FIELDS = {"run", "test_id", "result", "reason", "link"}


def run_name(group, inputs):
    """The CRD kit runs one group once per signing algorithm, so the algorithm is part of the name."""
    name = group or "suite"
    algorithm = inputs.get("encryption_method")
    return f"{name}:{algorithm}" if algorithm else name


def load_known_failures(path, suites):
    known = json.loads(path.read_text())
    for kit, entries in known.items():
        if kit not in suites:
            raise ValueError(f"unknown kit in {path.name}: {kit}")
        for entry in entries:
            if set(entry) != ENTRY_FIELDS or not all(str(value).strip() for value in entry.values()):
                raise ValueError(f"{kit}: every entry needs exactly {', '.join(sorted(ENTRY_FIELDS))}: {entry}")
            if entry["result"] not in LISTABLE:
                raise ValueError(f"{kit}: only fail and skip can be listed: {entry['test_id']}")
            if not entry["test_id"].startswith(f"{suites[kit]}-"):
                raise ValueError(f"{kit}: not a full test ID of {suites[kit]}: {entry['test_id']}")
        repeated = [key for key, count in Counter((e["run"], e["test_id"]) for e in entries).items() if count > 1]
        if repeated:
            raise ValueError(f"{kit}: listed more than once: {repeated}")
    return known


def is_failure(row):
    return row["result"] in FAILING or (row["result"] == "skip" and not row.get("optional", False))


def tests_of(record):
    return [row for row in record.get("results", []) if "test_id" in row]


def incomplete_reasons(records):
    if not records:
        return ["the kit has no test runs"]
    reasons = []
    for name, count in Counter(record["run"] for record in records).items():
        if count > 1:
            reasons.append(f"{name}: run name used {count} times")
    for record in records:
        name, tests = record["run"], tests_of(record)
        if record["status"] != "done":
            reasons.append(f"{name}: {record['status']}")
        elif not any(row["result"] in {"pass", "fail", "error"} for row in tests):
            reasons.append(f"{name}: no test was executed")
        if any(row["result"] in UNFINISHED for row in tests):
            reasons.append(f"{name}: a test did not finish")
        if len({row["test_id"] for row in tests}) != len(tests):
            reasons.append(f"{name}: a test reported more than one result")
    if not any(row["result"] == "pass" for record in records for row in tests_of(record)):
        reasons.append("no test passed in the kit")
    return reasons


def compare(records, known):
    rows = {(record["run"], row["test_id"]): row for record in records for row in tests_of(record)}
    listed = {(entry["run"], entry["test_id"]): entry for entry in known}
    report = {"new": [], "known": [], "fixed": [], "missing": [], "skipped": []}

    def found(category, key, result, **details):
        report[category].append({"run": key[0], "test_id": key[1], "result": result, **details})

    for key, row in rows.items():
        if row["result"] in {"skip", "omit"}:
            found("skipped", key, row["result"], optional=row.get("optional", False))
        if key not in listed and is_failure(row):
            found("new", key, row["result"])
    for key, entry in listed.items():
        row = rows.get(key)
        result = row["result"] if row else "not run"
        details = {"reason": entry["reason"], "link": entry["link"]}
        if result == "pass":
            found("fixed", key, result, **details)
        elif row and is_failure(row) and result == entry["result"]:
            found("known", key, result, **details)
        elif row and result in FAILING:
            found("new", key, result, listed_as=entry["result"])
        else:
            found("missing", key, result, **details)
    report["incomplete"] = incomplete_reasons(records)
    return report


def passed(report):
    return not any(report[category] for category in ("new", "fixed", "missing", "incomplete"))


def summary(kit, report):
    lines = [f"{kit}: {'passed' if passed(report) else 'failed'}"]
    lines += [f"  incomplete: {reason}" for reason in report["incomplete"]]
    for category in ("new", "fixed", "missing", "known", "skipped"):
        lines.append(f"  {category}: {len(report[category])}")
        lines += [f"    {row['result']} {row['run']} {row['test_id']}" for row in report[category]]
    return "\n".join(lines)
