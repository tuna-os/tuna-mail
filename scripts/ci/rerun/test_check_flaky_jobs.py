import datetime
import os
import sys
import unittest

# `python3 -I` leaves the script's directory off sys.path.
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import check_flaky_jobs as chk  # noqa: E402
import classify  # noqa: E402

FLAKY_FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)),
                          "..", "..", "..", ".github", "flaky-jobs.yml")
TODAY = datetime.date(2026, 12, 20)
GOOD = """jobs:
  - name: build / unit
    repo: tuna-os/tuna-mail
    issue: tuna-os/tuna-mail#1
    expires: 2027-01-31
"""


def errors(text):
    return chk.check(chk.parse(text), TODAY)


class CheckFlakyJobsTest(unittest.TestCase):
    def test_empty_list(self):
        self.assertEqual(chk.parse("jobs: []\n"), [])
        self.assertEqual(errors("jobs: []\n"), [])

    def test_valid_entry(self):
        self.assertEqual([e["name"] for e in chk.parse(GOOD)], ["build / unit"])
        self.assertEqual(errors(GOOD), [])

    def test_expired(self):
        self.assertEqual(
            errors(GOOD.replace("2027-01-31", "2026-12-19")),
            ["build / unit: expired on 2026-12-19; remove or re-justify"])

    def test_missing_field(self):
        for field in ("repo", "issue", "expires"):
            with self.subTest(field):
                text = "".join(line for line in GOOD.splitlines(keepends=True)
                               if not line.startswith(f"    {field}:"))
                self.assertEqual(errors(text),
                                 [f"build / unit: missing field '{field}'"])

    def test_missing_name(self):
        text = "jobs:\n  - repo: a/b\n    issue: a/b#1\n    expires: 2027-01-31\n"
        self.assertEqual(errors(text), ["#1: missing field 'name'"])

    def test_invalid_date(self):
        self.assertEqual(
            errors(GOOD.replace("2027-01-31", "2027-02-30")),
            ["build / unit: invalid expires '2027-02-30' (want YYYY-MM-DD)"])

    def test_required_without_decision(self):
        self.assertEqual(
            errors(GOOD + "    required: true\n"),
            ["build / unit: required gate without maintainer_decision"])

    def test_required_with_decision(self):
        text = (GOOD + "    required: true\n"
                "    maintainer_decision: https://example.org/d\n")
        self.assertEqual(errors(text), [])

    def test_real_file_reads_the_same_as_in_classify(self):
        # The checker and the rerunner (ci-rerun.yml) each parse the list; they
        # must see the same jobs and expiry dates. Independent of today's date.
        with open(FLAKY_FILE, encoding="utf-8") as fh:
            text = fh.read()
        checked = [(e["name"], datetime.date.fromisoformat(e["expires"]))
                   for e in chk.parse(text)]
        self.assertEqual(sorted(checked), sorted(classify.parse_flaky(text).items()))


if __name__ == "__main__":
    unittest.main()
