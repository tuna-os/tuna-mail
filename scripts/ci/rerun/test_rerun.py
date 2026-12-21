import contextlib
import datetime
import io
import json
import os
import sys
import tempfile
import unittest
from unittest import mock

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

    def test_connection_error_in_test_stack_trace_not_infra(self):
        for error in (
            "java.net.SocketException: Connection reset by peer",
            "java.net.ConnectException: Connection timed out",
        ):
            log = f"SmtpTransportTest > sends mail FAILED\n    {error}\n        at SmtpTransport.kt:42"
            with self.subTest(error):
                self.assertFalse(rr.is_infra(log))

    def test_connection_error_while_downloading_is_infra(self):
        for log in (
            "curl: (28) Failed to connect to example.org port 443: Connection timed out",
            "fatal: unable to access 'https://example.org/': Recv failure: Connection reset by peer",
            "read tcp 10.0.0.1:1->10.0.0.2:443: read: connection reset by peer",
            "> Could not GET 'https://example.org/a.pom'.\n   > Connection reset by peer",
        ):
            with self.subTest(log):
                self.assertTrue(rr.is_infra(log))


class PlanTest(unittest.TestCase):
    def run_plan(self, failed, logs, flaky=frozenset(), prior=()):
        failed = [{"conclusion": "failure", **j} for j in failed]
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
        log = "could not resolve host\n" + "line\n" * 200 + "test failed"
        self.assertEqual(self.run_plan([{"name": "a"}], {"a": log}), ([], ["a"]))

    def test_same_sha_skipped(self):
        prior = [{"name": "a", "conclusion": "failure"}]
        logs = {"a": "lost communication with the server"}
        self.assertEqual(self.run_plan([{"name": "a"}], logs, prior=prior), ([], ["a"]))

    def test_only_failure_conclusion_eligible(self):
        logs = {"a": "lost communication with the server"}
        for conclusion in ("timed_out", "cancelled", None):
            with self.subTest(conclusion):
                jobs = [{"name": "a", "conclusion": conclusion}]
                self.assertEqual(self.run_plan(jobs, logs, flaky={"a"}), ([], ["a"]))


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
        # A flake is recovered even when deterministic jobs also failed.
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


INFRA_LOG = "lost communication with the server"
TEST_LOG = "assertion failed"


class FakeGitHub:
    """Stands in for rr.gh. Like GitHub, it lists only the latest attempt's
    jobs unless filter=all, and rejects a rerun of a run already in progress."""

    def __init__(self, jobs, logs, prior_attempts=()):
        self.jobs, self.logs, self.prior_attempts = jobs, logs, prior_attempts
        self.posts = []

    def __call__(self, *args, check=True):
        path = args[-1]
        if "POST" in args:
            self.posts.append(path)
            if len(self.posts) > 1:
                raise RuntimeError("HTTP 403: The workflow run containing this job is already running")
            return ""
        if path.endswith("/logs"):
            return self.logs[int(path.split("/")[-2])]
        if path.startswith("repos/o/r/actions/workflows/7/runs?"):
            runs = [{"id": 100}] + ([{"id": 99}] if self.prior_attempts else [])
            return json.dumps([{"workflow_runs": runs}])
        if path.startswith("repos/o/r/actions/runs/99/jobs"):
            attempts = self.prior_attempts if "filter=all" in path else self.prior_attempts[-1:]
            return json.dumps([{"jobs": [j for attempt in attempts for j in attempt]}])
        if path.startswith("repos/o/r/actions/runs/100/jobs"):
            return json.dumps([{"jobs": self.jobs}])
        raise AssertionError(f"unexpected call: {args}")


def job(job_id, name, conclusion="failure"):
    return {"id": job_id, "name": name, "conclusion": conclusion}


class MainTest(unittest.TestCase):
    def run_main(self, github, **extra_env):
        with tempfile.NamedTemporaryFile("w", suffix=".yml") as flaky:
            flaky.write("entries: []\n")
            flaky.flush()
            env = {
                "GH_REPO": "o/r",
                "RUN_ID": "100",
                "RUN_ATTEMPT": "1",
                "HEAD_SHA": "abc",
                "WORKFLOW_ID": "7",
                "FLAKY_FILE": flaky.name,
                "DRY_RUN": "false",
                **extra_env,
            }
            out = io.StringIO()
            patches = mock.patch.dict(os.environ, env), mock.patch.object(rr, "gh", github)
            with patches[0], patches[1], contextlib.redirect_stdout(out):
                self.assertEqual(rr.main(), 0)
        return out.getvalue()

    def test_all_eligible_rerun_in_one_request(self):
        jobs = [job(1, "a"), job(2, "b"), job(3, "ok", "success"), job(4, "off", "skipped")]
        github = FakeGitHub(jobs, {1: INFRA_LOG, 2: INFRA_LOG})
        self.run_main(github)
        self.assertEqual(github.posts, ["repos/o/r/actions/runs/100/rerun-failed-jobs"])

    def test_mixed_run_reruns_one_eligible_job_and_logs_the_rest(self):
        jobs = [job(1, "a"), job(2, "b"), job(3, "c")]
        github = FakeGitHub(jobs, {1: TEST_LOG, 2: INFRA_LOG, 3: INFRA_LOG})
        out = self.run_main(github)
        self.assertEqual(github.posts, ["repos/o/r/actions/jobs/2/rerun"])
        self.assertIn("not rerun: c", out)

    def test_timed_out_or_cancelled_job_blocks_rerun_failed_jobs(self):
        for conclusion in ("timed_out", "cancelled"):
            with self.subTest(conclusion):
                jobs = [job(1, "a"), job(2, "b", conclusion)]
                github = FakeGitHub(jobs, {1: INFRA_LOG, 2: INFRA_LOG})
                self.run_main(github)
                self.assertEqual(github.posts, ["repos/o/r/actions/jobs/1/rerun"])

    def test_failure_on_earlier_attempt_of_another_run_blocks_rerun(self):
        attempts = [[job(1, "a")], [job(2, "a", "success")]]
        github = FakeGitHub([job(3, "a")], {3: INFRA_LOG}, prior_attempts=attempts)
        self.run_main(github)
        self.assertEqual(github.posts, [])

    def test_deterministic_failure_not_rerun(self):
        github = FakeGitHub([job(1, "a")], {1: TEST_LOG})
        self.run_main(github)
        self.assertEqual(github.posts, [])

    def test_second_attempt_not_rerun(self):
        github = FakeGitHub([job(1, "a")], {1: INFRA_LOG})
        self.run_main(github, RUN_ATTEMPT="2")
        self.assertEqual(github.posts, [])

    def test_dry_run_sends_no_request(self):
        github = FakeGitHub([job(1, "a")], {1: INFRA_LOG})
        self.run_main(github, DRY_RUN="true")
        self.assertEqual(github.posts, [])


if __name__ == "__main__":
    unittest.main()
