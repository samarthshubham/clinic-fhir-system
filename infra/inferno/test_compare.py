import json
import pathlib
import tempfile
import unittest

import compare
import run

SUITES = {"dtr": "dtr_suite"}


def row(test, result, **extra):
    return {"test_id": f"dtr_suite-{test}", "result": result, **extra}


def record(*rows, name="operations", status="done"):
    return {"run": name, "status": status, "results": list(rows)}


def entry(test, result="fail", name="operations"):
    return {
        "run": name,
        "test_id": f"dtr_suite-{test}",
        "result": result,
        "reason": "Documented gap",
        "link": "https://example.org/issue",
    }


def tests(report, category):
    return [item["test_id"].removeprefix("dtr_suite-") for item in report[category]]


class CompareTest(unittest.TestCase):
    def test_passes_when_every_failure_is_listed(self):
        report = compare.compare(
            [record(row("ok", "pass"), row("gap", "fail"), row("chain", "skip"))],
            [entry("gap"), entry("chain", "skip")],
        )
        self.assertTrue(compare.passed(report))
        self.assertEqual(["gap", "chain"], tests(report, "known"))

    def test_fails_on_a_new_failure(self):
        report = compare.compare([record(row("ok", "pass"), row("broken", "fail"))], [])
        self.assertFalse(compare.passed(report))
        self.assertEqual(["broken"], tests(report, "new"))

    def test_fails_on_an_error_result_even_when_the_test_is_listed_as_failing(self):
        report = compare.compare([record(row("ok", "pass"), row("gap", "error"))], [entry("gap")])
        self.assertFalse(compare.passed(report))
        self.assertEqual(["gap"], tests(report, "new"))

    def test_fails_on_a_fixed_failure(self):
        report = compare.compare([record(row("ok", "pass"), row("gap", "pass"))], [entry("gap")])
        self.assertFalse(compare.passed(report))
        self.assertEqual(["gap"], tests(report, "fixed"))

    def test_fails_when_a_listed_test_no_longer_runs(self):
        for results in ([], [row("gap", "omit")], [row("gap", "skip")], [row("gap", "skip", optional=True)]):
            with self.subTest(results=results):
                report = compare.compare([record(row("ok", "pass"), *results)], [entry("gap")])
                self.assertFalse(compare.passed(report))
                self.assertEqual(["gap"], tests(report, "missing"))

    def test_fails_when_a_listed_skip_now_fails(self):
        report = compare.compare([record(row("ok", "pass"), row("chain", "fail"))], [entry("chain", "skip")])
        self.assertEqual(["chain"], tests(report, "new"))

    def test_an_optional_skip_passes_and_is_shown(self):
        report = compare.compare([record(row("ok", "pass"), row("card", "skip", optional=True))], [])
        self.assertTrue(compare.passed(report))
        self.assertEqual(["card"], tests(report, "skipped"))

    def test_an_unlisted_required_skip_or_optional_failure_is_new(self):
        report = compare.compare(
            [record(row("ok", "pass"), row("chain", "skip"), row("check", "fail", optional=True))], []
        )
        self.assertEqual(["chain", "check"], tests(report, "new"))

    def test_an_entry_covers_one_run_only(self):
        report = compare.compare(
            [
                record(row("ok", "pass"), row("gap", "fail"), name="sign:ES384"),
                record(row("ok", "pass"), row("gap", "fail"), name="sign:RS384"),
            ],
            [entry("gap", name="sign:ES384")],
        )
        self.assertEqual([("sign:RS384", "fail")], [(item["run"], item["result"]) for item in report["new"]])

    def test_fails_on_an_incomplete_kit(self):
        cases = {
            "no runs": [],
            "timed out": [record(row("ok", "pass"), status="running")],
            "request error": [record(row("ok", "pass")), {"run": "other", "status": "RuntimeError"}],
            "empty run": [record(row("ok", "pass")), record(name="other")],
            "nothing executed": [record(row("ok", "pass")), record(row("x", "omit"), name="other")],
            "unfinished test": [record(row("ok", "pass"), row("late", "wait"))],
            "nothing passed": [record(row("gap", "fail"))],
            "repeated run": [record(row("ok", "pass")), record(row("ok", "pass"))],
            "repeated result": [record(row("ok", "pass"), row("ok", "pass"))],
        }
        for case, records in cases.items():
            with self.subTest(case):
                report = compare.compare(records, [entry("gap")] if case == "nothing passed" else [])
                self.assertTrue(report["incomplete"])
                self.assertFalse(compare.passed(report))

    def test_summary_separates_the_categories(self):
        report = compare.compare([record(row("ok", "pass"), row("gap", "fail"), row("new", "fail"))], [entry("gap")])
        summary = compare.summary("dtr", report)
        self.assertIn("dtr: failed", summary)
        self.assertIn("  new: 1\n    fail operations dtr_suite-new", summary)
        self.assertIn("  known: 1\n    fail operations dtr_suite-gap", summary)
        self.assertIn("  fixed: 0", summary)


class KnownFailuresFileTest(unittest.TestCase):
    def load(self, content, suites=SUITES):
        with tempfile.TemporaryDirectory() as directory:
            path = pathlib.Path(directory) / "known-failures.json"
            path.write_text(json.dumps(content))
            return compare.load_known_failures(path, suites)

    def test_the_committed_list_is_valid(self):
        known = compare.load_known_failures(run.KNOWN_FAILURES, run.SUITES)
        for entries in known.values():
            for item in entries:
                self.assertTrue(item["link"].startswith("https://github.com/samarthshubham/clinic-fhir-system/"))

    def test_rejects_entries_that_could_match_more_than_one_exact_test(self):
        invalid = {
            "unknown kit": {"crd": []},
            "group or wildcard": {"dtr": [entry("gap") | {"test_id": "dtr_*"}]},
            "missing reason": {"dtr": [entry("gap") | {"reason": " "}]},
            "extra field": {"dtr": [entry("gap") | {"group": "all"}]},
            "error listed": {"dtr": [entry("gap", "error")]},
            "duplicate": {"dtr": [entry("gap"), entry("gap")]},
        }
        for case, content in invalid.items():
            with self.subTest(case), self.assertRaises(ValueError):
                self.load(content)


if __name__ == "__main__":
    unittest.main()
