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

    def test_hosted_runner_mention_not_infra(self):
        # Generic mention must not classify as infra.
        self.assertIsNone(rr.classify({"name": "x"}, set(), "the hosted runner finished the build"))

    def test_hosted_runner_lost_message_is_infra(self):
        # The specific lost-communication message is still infra via the
        # "lost communication with the server" pattern.
        self.assertEqual(
            rr.classify({"name": "x"}, set(), "The hosted runner lost communication with the server"),
            "infra",
        )

    def test_runner_lost_generic_not_infra(self):
        self.assertIsNone(rr.classify({"name": "x"}, set(), "runner lost"))

    def test_read_timed_out_generic_not_infra(self):
        self.assertIsNone(rr.classify({"name": "x"}, set(), "read timed out"))


class PlanTest(unittest.TestCase):
    def run_plan(self, failed, logs, flaky=frozenset(), prior=()):
        return rr.plan(failed, list(prior), set(flaky), lambda j: "", lambda j: logs[j["name"]])

    def test_two_infra_jobs_both_eligible(self):
        jobs = [{"name": "a"}, {"name": "b"}]
        logs = {"a": "could not resolve host", "b": "lost communication with the server"}
        self.assertEqual(self.run_plan(jobs, logs), (["a", "b"], []))

    def test_mixed_has_skipped(self):
        jobs = [{"name": "a"}, {"name": "b"}]
        logs = {"a": "could not resolve host", "b": "assertion failed"}
        self.assertEqual(self.run_plan(jobs, logs), (["a"], ["b"]))

    def test_early_log_noise_ignored(self):
        log = "connection timed out\n" + "line\n" * 200 + "test failed"
        self.assertEqual(self.run_plan([{"name": "a"}], {"a": log}), ([], ["a"]))

    def test_same_sha_skipped(self):
        prior = [{"name": "a", "conclusion": "failure"}]
        logs = {"a": "lost communication with the server"}
        self.assertEqual(self.run_plan([{"name": "a"}], logs, prior=prior), ([], ["a"]))


class CheckRunIdTest(unittest.TestCase):
    def test_parses_id(self):
        job = {"check_run_url": "https://api.github.com/repos/o/r/check-runs/12345"}
        self.assertEqual(rr.check_run_id(job), "12345")

    def test_missing_url(self):
        self.assertIsNone(rr.check_run_id({}))
        self.assertIsNone(rr.check_run_id({"check_run_url": ""}))

    def test_non_numeric_suffix(self):
        job = {"check_run_url": "https://api.github.com/repos/o/r/check-runs/"}
        self.assertIsNone(rr.check_run_id(job))


class ShouldRerunTest(unittest.TestCase):
    def test_all_eligible_reruns(self):
        self.assertTrue(rr.should_rerun(["a"], []))

    def test_mixed_reruns_eligible_only(self):
        # Per-job reruns recover flakes even when deterministic jobs also failed.
        self.assertTrue(rr.should_rerun(["a"], ["b"]))

    def test_none_eligible_no_rerun(self):
        self.assertFalse(rr.should_rerun([], ["b"]))

    def test_empty_no_rerun(self):
        self.assertFalse(rr.should_rerun([], []))


class EligibleJobIdsTest(unittest.TestCase):
    def test_maps_names_to_ids(self):
        failed = [{"name": "a", "id": 11}, {"name": "b", "id": 22}]
        self.assertEqual(rr.eligible_job_ids(failed, ["b"]), [22])

    def test_ignores_unknown_names(self):
        failed = [{"name": "a", "id": 11}]
        self.assertEqual(rr.eligible_job_ids(failed, ["c"]), [])


class RerunJobsTest(unittest.TestCase):
    def test_calls_per_job_api(self):
        calls = []

        def fake_gh(*args, **kwargs):
            calls.append(args)
            return ""

        rr.rerun_jobs("o/r", [11, 22], False, fake_gh)
        self.assertEqual(
            calls,
            [
                ("api", "-X", "POST", "repos/o/r/actions/jobs/11/rerun"),
                ("api", "-X", "POST", "repos/o/r/actions/jobs/22/rerun"),
            ],
        )
        for call in calls:
            self.assertNotIn("rerun-failed-jobs", call[3])

    def test_dry_run_no_calls(self):
        calls = []
        result = rr.rerun_jobs("o/r", [11], True, lambda *a, **k: calls.append(a))
        self.assertEqual(result, [11])
        self.assertEqual(calls, [])

    def test_empty_no_calls(self):
        calls = []
        result = rr.rerun_jobs("o/r", [], False, lambda *a, **k: calls.append(a))
        self.assertEqual(result, [])
        self.assertEqual(calls, [])


if __name__ == "__main__":
    unittest.main()
