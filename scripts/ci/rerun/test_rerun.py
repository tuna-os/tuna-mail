import datetime
import os
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import check_flaky_jobs as chk  # noqa: E402
import rerun_infra_failures as rr  # noqa: E402

TODAY = datetime.date(2026, 12, 20)
GOOD = """entries:
  - job: build / unit
    repo: tuna-os/tuna-mail
    issue: tuna-os/tuna-mail#1
    expires: 2027-01-31
"""


class CheckerTest(unittest.TestCase):
    def test_empty_ok(self):
        self.assertEqual(chk.check(chk.parse("entries: []\n"), TODAY), [])

    def test_valid_entry(self):
        self.assertEqual(chk.check(chk.parse(GOOD), TODAY), [])

    def test_expired(self):
        errs = chk.check(chk.parse(GOOD.replace("2027-01-31", "2026-12-19")), TODAY)
        self.assertTrue(any("expired" in e for e in errs))

    def test_missing_field(self):
        errs = chk.check(chk.parse(GOOD.replace("    issue: tuna-os/tuna-mail#1\n", "")), TODAY)
        self.assertTrue(any("issue" in e for e in errs))

    def test_required_needs_decision(self):
        text = GOOD + "    required: true\n"
        self.assertTrue(chk.check(chk.parse(text), TODAY))
        text += "    maintainer_decision: https://example.org/d\n"
        self.assertEqual(chk.check(chk.parse(text), TODAY), [])


class ClassifyTest(unittest.TestCase):
    def test_infra_text(self):
        job = {"name": "x"}
        self.assertEqual(rr.classify(job, set(), "The runner has received a shutdown signal"), "infra")

    def test_deterministic_not_rerun(self):
        self.assertIsNone(rr.classify({"name": "x"}, set(), "error: test failed"))

    def test_flake_listed(self):
        self.assertEqual(rr.classify({"name": "x"}, {"x"}, ""), "flake")

    def test_expired_flake_ignored(self):
        entries = chk.parse(GOOD)
        self.assertEqual(rr.active_flaky_jobs(entries, "tuna-os/tuna-mail", TODAY), {"build / unit"})
        late = datetime.date(2027, 2, 1)
        self.assertEqual(rr.active_flaky_jobs(entries, "tuna-os/tuna-mail", late), set())

    def test_same_sha_failure(self):
        prior = [{"name": "x", "conclusion": "failure"}]
        self.assertTrue(rr.failed_before_on_sha("x", prior))
        self.assertFalse(rr.failed_before_on_sha("y", prior))


class PlanTest(unittest.TestCase):
    def run_plan(self, failed, logs, flaky=frozenset(), prior=()):
        return rr.plan(failed, list(prior), set(flaky), lambda j: "", lambda j: logs[j["name"]])

    def test_two_infra_jobs_both_eligible(self):
        jobs = [{"name": "a"}, {"name": "b"}]
        logs = {"a": "could not resolve host", "b": "runner lost"}
        self.assertEqual(self.run_plan(jobs, logs), (["a", "b"], []))

    def test_mixed_has_skipped(self):
        jobs = [{"name": "a"}, {"name": "b"}]
        logs = {"a": "could not resolve host", "b": "assertion failed"}
        self.assertEqual(self.run_plan(jobs, logs), (["a"], ["b"]))

    def test_early_log_noise_ignored(self):
        log = "read timed out\n" + "line\n" * 200 + "test failed"
        self.assertEqual(self.run_plan([{"name": "a"}], {"a": log}), ([], ["a"]))

    def test_same_sha_skipped(self):
        prior = [{"name": "a", "conclusion": "failure"}]
        self.assertEqual(self.run_plan([{"name": "a"}], {"a": "runner lost"}, prior=prior), ([], ["a"]))


if __name__ == "__main__":
    unittest.main()
