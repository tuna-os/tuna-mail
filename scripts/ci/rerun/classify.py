#!/usr/bin/env python3
"""Classify failed CI jobs and decide whether one automatic rerun is allowed.

Rule (tuna-os/ci docs/rerun-policy.md): classify first, rerun once, and only
when every failed job is an infra failure or a listed, unexpired flake.
A deterministic red is never rerun without a new commit.
"""
import datetime
import re
import sys

# Steps that run before or around user code; a failure there is infra.
INFRA_STEP = re.compile(
    r"^(Set up job|Initialize containers|Complete job|Post .*|Run actions/.*)$"
)


def parse_flaky(text):
    """Return {job name: expiry date} from the flat flaky-jobs.yml format."""
    entries, current = {}, None
    for line in text.splitlines():
        m = re.match(r"\s*-\s*name:\s*(.+?)\s*$", line)
        if m:
            current = m.group(1).strip("'\"")
            continue
        m = re.match(r"\s*expires:\s*(\d{4}-\d{2}-\d{2})\s*$", line)
        if m and current:
            entries[current] = datetime.date.fromisoformat(m.group(1))
    return entries


def classify_job(job, flaky, today):
    """Return 'infra', 'flake' or 'deterministic' for one unsuccessful job."""
    # A job-level timeout, cancellation, or required action is deterministic:
    # never infra, never flake, never rerun.
    if job.get("conclusion") in ("timed_out", "cancelled", "action_required"):
        return "deterministic"
    steps = job.get("steps", [])
    # A cancelled step means the job hit its timeout (or was cancelled):
    # treat as deterministic, never as infra or flake.
    if any(s.get("conclusion") == "cancelled" for s in steps):
        return "deterministic"
    failed = [s for s in steps if s.get("conclusion") == "failure"]
    # No recorded failed step is unexplained, so it is not assumed to be infra.
    if failed and all(INFRA_STEP.match(s["name"]) for s in failed):
        return "infra"
    expiry = flaky.get(job["name"])
    if expiry is not None and today <= expiry:
        return "flake"
    return "deterministic"


def should_rerun(jobs, flaky, today, run_attempt):
    """At most one rerun, and only if every unsuccessful job is infra/flake."""
    if run_attempt > 1:
        return False
    unsuccessful = [j for j in jobs
                    if j.get("conclusion") not in ("success", "skipped")]
    if not unsuccessful:
        return False
    return all(classify_job(j, flaky, today) != "deterministic"
               for j in unsuccessful)


if __name__ == "__main__":
    import json
    import os
    import subprocess

    repo, run_id = os.environ["REPO"], os.environ["RUN_ID"]
    attempt = int(os.environ["RUN_ATTEMPT"])
    with open(sys.argv[1], encoding="utf-8") as fh:
        flaky = parse_flaky(fh.read())
    out = subprocess.run(
        ["gh", "api", "--paginate", "--slurp",
         f"repos/{repo}/actions/runs/{run_id}/jobs?filter=latest&per_page=100"],
        check=True, capture_output=True, text=True,
    ).stdout
    jobs = [j for page in json.loads(out) for j in page["jobs"]]
    today = datetime.datetime.now(datetime.timezone.utc).date()
    for j in jobs:
        if j.get("conclusion") not in ("success", "skipped"):
            print(f"job {j['name']!r}: {classify_job(j, flaky, today)}")
    rerun = should_rerun(jobs, flaky, today, attempt)
    print(f"rerun={rerun}")
    if rerun:
        subprocess.run(["gh", "run", "rerun", run_id, "--repo", repo, "--failed"],
                       check=True)
