import datetime
import os
import unittest

import classify

FLAKY_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                          "..", "..", "..", ".github", "flaky-jobs.yml")
TODAY = datetime.date(2026, 12, 20)
FLAKY = {"Quality - Lint": datetime.date(2027, 3, 20),
         "Old": datetime.date(2026, 1, 1)}


def job(name, *steps, conclusion="failure"):
    return {"name": name, "conclusion": conclusion,
            "steps": [{"name": n, "conclusion": c} for n, c in steps]}


class ClassifyTest(unittest.TestCase):
    def test_parse_flaky_file(self):
        with open(FLAKY_FILE, encoding="utf-8") as fh:
            parsed = classify.parse_flaky(fh.read())
        self.assertEqual(set(parsed), {"Quality - Lint", "Quality - Unit tests"})

    def test_listed_flake_reruns_once(self):
        j = [job("Quality - Lint", ("Run lint", "failure"))]
        self.assertTrue(classify.should_rerun(j, FLAKY, TODAY, 1))
        self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 2))

    def test_deterministic_red_not_rerun(self):
        j = [job("Compile", ("Run build", "failure"))]
        self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_expired_entry_not_rerun(self):
        j = [job("Old", ("Run tests", "failure"))]
        self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_infra_failure_rerun(self):
        j = [job("Compile", ("Set up job", "failure"))]
        self.assertTrue(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_checkout_failure_is_infra(self):
        j = [job("Compile", ("Checkout the repo", "failure"))]
        self.assertEqual(classify.classify_job(j[0], FLAKY, TODAY), "infra")
        self.assertTrue(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_action_and_user_step_failures_are_not_infra(self):
        for step_name in (
            "Run actions/example@v1",
            "Run user-defined action",
            "Post actions/example@v1",
        ):
            with self.subTest(step_name=step_name):
                j = [job("Compile", (step_name, "failure"))]
                self.assertEqual(
                    classify.classify_job(j[0], FLAKY, TODAY), "deterministic"
                )
                self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_mixed_with_deterministic_not_rerun(self):
        j = [job("Quality - Lint", ("Run lint", "failure")),
             job("Compile", ("Run build", "failure"))]
        self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_timeout_cancelled_step_not_rerun(self):
        j = [job("Quality - Lint", ("Run lint", "cancelled"))]
        self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_job_level_timed_out_not_rerun(self):
        j = [job("Quality - Lint", ("Run lint", "failure"),
                 conclusion="timed_out")]
        self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_job_level_cancelled_not_rerun(self):
        j = [job("Quality - Lint", ("Run lint", "failure"),
                 conclusion="cancelled")]
        self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_job_level_action_required_not_rerun(self):
        j = [job("Quality - Lint", ("Run lint", "failure"),
                 conclusion="action_required")]
        self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_timed_out_mixed_with_flake_not_rerun(self):
        j = [job("Quality - Lint", ("Run lint", "failure")),
             job("Compile", ("Run build", "failure"),
                 conclusion="timed_out")]
        self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_success_and_skipped_ignored(self):
        j = [job("Quality - Lint", ("Run lint", "failure")),
             job("Other", ("Run x", "success"), conclusion="success"),
             job("Skipped", conclusion="skipped")]
        self.assertTrue(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_no_failed_step_not_infra(self):
        j = [job("Compile", ("Run build", "success"))]
        self.assertFalse(classify.should_rerun(j, FLAKY, TODAY, 1))

    def test_no_failures(self):
        self.assertFalse(classify.should_rerun([], FLAKY, TODAY, 1))

    def test_flake_failed_before_on_same_sha_not_rerun(self):
        j = [job("Quality - Lint", ("Run lint", "failure"))]
        self.assertFalse(classify.should_rerun(
            j, FLAKY, TODAY, 1, failed_before={"Quality - Lint"}))

    def test_infra_failed_before_on_same_sha_not_rerun(self):
        j = [job("Compile", ("Set up job", "failure"))]
        self.assertFalse(classify.should_rerun(
            j, FLAKY, TODAY, 1, failed_before={"Compile"}))

    def test_one_of_several_failed_before_not_rerun(self):
        j = [job("Quality - Lint", ("Run lint", "failure")),
             job("Compile", ("Set up job", "failure"))]
        self.assertFalse(classify.should_rerun(
            j, FLAKY, TODAY, 1, failed_before={"Compile"}))

    def test_other_job_failed_before_still_rerun(self):
        # "Compile" failed before but succeeds in this run, so it does not block.
        j = [job("Quality - Lint", ("Run lint", "failure")),
             job("Compile", ("Run build", "success"), conclusion="success")]
        self.assertTrue(classify.should_rerun(
            j, FLAKY, TODAY, 1, failed_before={"Compile"}))

    def test_listed_job_with_deterministic_log_not_rerun(self):
        # A listed job is a flake only for failures that can be flaky: lint
        # findings and compile errors fail the same way on every attempt.
        logs = {
            "lint findings": "2026-12-22T10:00:00Z Lint found 3 errors, 5 warnings",
            "lint aborted": "Lint found errors in the project; aborting build.",
            "kotlin compile": "2026-12-22T10:00:00Z e: file:///w/Foo.kt:3:5 Unresolved reference: x",
            "java compile": "/w/src/Foo.java:12: error: cannot find symbol",
            "kotlin compilation error": "> Compilation error. See log for more details",
            "unit test count": "2026-12-22T10:00:00Z 120 tests completed, 2 failed",
            "unit test case": "2026-12-22T10:00:00Z FooTest > bar() FAILED",
            "unit test summary": "> There were failing tests. See the report at: file:///w",
        }
        for label, log in logs.items():
            with self.subTest(label=label):
                j = job("Quality - Lint", ("Running Android lint", "failure"))
                j["log"] = log
                self.assertEqual(classify.classify_job(j, FLAKY, TODAY),
                                 "deterministic")
                self.assertFalse(classify.should_rerun([j], FLAKY, TODAY, 1))

    def test_listed_job_with_other_log_still_rerun(self):
        for log in ("Connection reset", "Lint found 0 errors, 4 warnings", "",
                    "120 tests completed, 0 failed"):
            with self.subTest(log=log):
                j = job("Quality - Lint", ("Running Android lint", "failure"))
                j["log"] = log
                self.assertEqual(classify.classify_job(j, FLAKY, TODAY), "flake")
                self.assertTrue(classify.should_rerun([j], FLAKY, TODAY, 1))

    def test_deterministic_log_blocks_mixed_rerun(self):
        lint = job("Quality - Lint", ("Running Android lint", "failure"))
        lint["log"] = "Lint found 1 errors, 0 warnings"
        other = job("Compile", ("Set up job", "failure"))
        self.assertFalse(classify.should_rerun([lint, other], FLAKY, TODAY, 1))

    def test_infra_failure_ignores_log(self):
        j = job("Compile", ("Set up job", "failure"))
        j["log"] = "Lint found 3 errors"
        self.assertEqual(classify.classify_job(j, FLAKY, TODAY), "infra")

    def test_failed_names(self):
        # filter=all lists every attempt: "Flaky" failed first, then passed.
        jobs = [job("Flaky"), job("Flaky", conclusion="success"),
                job("Slow", conclusion="timed_out"),
                job("Superseded", conclusion="cancelled"),
                job("Passed", conclusion="success"),
                job("Skipped", conclusion="skipped"),
                job("Running", conclusion=None)]
        self.assertEqual(classify.failed_names(jobs), {"Flaky", "Slow"})


if __name__ == "__main__":
    unittest.main()
