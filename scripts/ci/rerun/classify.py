#!/usr/bin/env python3
"""Classify failed CI jobs and decide whether one automatic rerun is allowed.

Rule (tuna-os/ci docs/rerun-policy.md): classify first, rerun once, and only
when every failed job is an infra failure or a listed, unexpired flake.
A deterministic red is never rerun without a new commit.
A job that already failed in another run of the same workflow on the same head
SHA is never rerun either, even when it classifies as infra or flake.
"""
import datetime
import re
import sys

# Steps that run before or around user code; a failure there is infra.
INFRA_STEP = re.compile(
    r"^(Set up job|Initialize containers|Complete job|Checkout the repo)$"
)

# Log lines that fail the same way on every attempt. A listed job whose log
# matches is a deterministic red, not a flake (tuna-os/tuna-mail#149).
DETERMINISTIC_LOG = re.compile(
    r"Lint found (?:[1-9]\d* errors?\b|errors\b)"
    r"|^(?:\S+\s+)?e: file://"
    r"|\.(?:java|kt):\d+: error:"
    r"|Compilation error\. See log"
    r"|\b\d+ tests? completed, [1-9]\d* failed"
    r"|^(?:\S+\s+)?\S+ > .+ FAILED$"
    r"|There were failing tests",
    re.MULTILINE,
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
    # A listed job is only a flake when its log shows no failure that repeats.
    if DETERMINISTIC_LOG.search(job.get("log") or ""):
        return "deterministic"
    expiry = flaky.get(job["name"])
    if expiry is not None and today <= expiry:
        return "flake"
    return "deterministic"


def failed_names(jobs):
    """Return the names of jobs that failed or timed out.

    Cancelled jobs do not count: the concurrency group cancels superseded runs.
    """
    return {j["name"] for j in jobs
            if j.get("conclusion") in ("failure", "timed_out")}


def should_rerun(jobs, flaky, today, run_attempt, failed_before=frozenset()):
    """At most one rerun, and only if every unsuccessful job is infra/flake.

    failed_before holds the names of jobs that already failed in another run of
    the same workflow on the same head SHA; any of them blocks the rerun.
    """
    if run_attempt > 1:
        return False
    unsuccessful = [j for j in jobs
                    if j.get("conclusion") not in ("success", "skipped")]
    if not unsuccessful:
        return False
    if any(j["name"] in failed_before for j in unsuccessful):
        return False
    return all(classify_job(j, flaky, today) != "deterministic"
               for j in unsuccessful)


if __name__ == "__main__":
    import json
    import os
    import subprocess

    def gh_api(*args):
        """Return the parsed JSON of a GET; an API error stops the script."""
        return json.loads(subprocess.run(
            ["gh", "api", *args], check=True, capture_output=True, text=True,
        ).stdout)

    def gh_items(path, key):
        """Return the items under key from every page of a list endpoint."""
        return [item for page in gh_api("--paginate", "--slurp", path)
                for item in page[key]]

    repo, run_id = os.environ["REPO"], os.environ["RUN_ID"]
    attempt = int(os.environ["RUN_ATTEMPT"])
    with open(sys.argv[1], encoding="utf-8") as fh:
        flaky = parse_flaky(fh.read())
    actions = f"repos/{repo}/actions"
    jobs = gh_items(f"{actions}/runs/{run_id}/jobs?filter=latest&per_page=100",
                    "jobs")
    today = datetime.datetime.now(datetime.timezone.utc).date()
    for j in jobs:
        # Only a listed job can be a flake, so only its log is needed. The log
        # is matched, never printed.
        if j.get("conclusion") == "failure" and j["name"] in flaky:
            done = subprocess.run(
                ["gh", "api", f"{actions}/jobs/{j['id']}/logs"],
                capture_output=True, text=True, errors="replace")
            j["log"] = done.stdout if done.returncode == 0 else ""
    for j in jobs:
        if j.get("conclusion") not in ("success", "skipped"):
            print(f"job {j['name']!r}: {classify_job(j, flaky, today)}")
    rerun = should_rerun(jobs, flaky, today, attempt)
    # Look at other runs only when a rerun is otherwise due, so that a normal
    # red costs no extra API calls.
    if rerun:
        run = gh_api(f"{actions}/runs/{run_id}")
        failed_before = set()
        for other in gh_items(
                f"{actions}/workflows/{run['workflow_id']}/runs"
                f"?head_sha={run['head_sha']}&per_page=100", "workflow_runs"):
            if int(other["id"]) != int(run_id):
                # filter=all also lists a job that failed on attempt 1 and
                # passed on attempt 2.
                failed_before |= failed_names(gh_items(
                    f"{actions}/runs/{other['id']}/jobs?filter=all&per_page=100",
                    "jobs"))
        for name in sorted(failed_names(jobs) & failed_before):
            print(f"job {name!r}: already failed on this SHA in another run")
        rerun = should_rerun(jobs, flaky, today, attempt, failed_before)
    print(f"rerun={rerun}")
    if rerun:
        subprocess.run(["gh", "run", "rerun", run_id, "--repo", repo, "--failed"],
                       check=True)
