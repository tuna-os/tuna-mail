#!/usr/bin/env python3
"""Classify failed jobs of a finished workflow run and rerun at most once
those that are infra failures or quarantined flakes.

Env: GH_REPO, RUN_ID, RUN_ATTEMPT, HEAD_SHA, WORKFLOW_ID, FLAKY_FILE (optional),
     DRY_RUN (optional, "true" to only print). Requires the gh CLI.
"""
import datetime
import json
import os
import subprocess
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from check_flaky_jobs import parse  # noqa: E402

INFRA_PATTERNS = (
    "the runner has received a shutdown signal",
    "lost communication with the server",
    "the hosted runner",
    "runner lost",
    "connection timed out",
    "connection reset by peer",
    "i/o timeout",
    "tls handshake timeout",
    "temporary failure in name resolution",
    "could not resolve host",
    "received http code 502",
    "received http code 503",
    "received http code 504",
    "503 service unavailable",
    "502 bad gateway",
    "504 gateway timeout",
    "toomanyrequests",
    "read timed out",
)


def is_infra(text):
    low = text.lower()
    return any(p in low for p in INFRA_PATTERNS)


def active_flaky_jobs(entries, repo, today):
    names = set()
    for e in entries:
        try:
            if e.get("repo") == repo and datetime.date.fromisoformat(e["expires"]) >= today:
                names.add(e["job"])
        except (KeyError, ValueError):
            continue
    return names


def classify(job, flaky, infra_text):
    """Return 'flake', 'infra' or None (deterministic: never rerun)."""
    if job["name"] in flaky:
        return "flake"
    if is_infra(infra_text):
        return "infra"
    return None


def failed_before_on_sha(job_name, prior_jobs):
    return any(j["name"] == job_name and j.get("conclusion") == "failure" for j in prior_jobs)


def gh(*args, check=True):
    r = subprocess.run(["gh", *args], capture_output=True, text=True)
    if check and r.returncode:
        raise RuntimeError(f"gh {' '.join(args)}: {r.stderr.strip()}")
    return r.stdout


def api_json(path):
    return json.loads(gh("api", "--paginate", "--slurp", path))


def main():
    repo, run_id = os.environ["GH_REPO"], os.environ["RUN_ID"]
    if os.environ.get("RUN_ATTEMPT", "1") != "1":
        print("run_attempt != 1: already retried, not rerunning")
        return 0
    dry = os.environ.get("DRY_RUN") == "true"
    flaky_path = os.environ.get("FLAKY_FILE", ".github/flaky-jobs.yml")
    with open(flaky_path, encoding="utf-8") as fh:
        flaky = active_flaky_jobs(parse(fh.read()), repo, datetime.date.today())

    jobs = [j for page in api_json(f"repos/{repo}/actions/runs/{run_id}/jobs") for j in page["jobs"]]
    failed = [j for j in jobs if j.get("conclusion") == "failure"]

    prior = []
    runs = api_json(
        f"repos/{repo}/actions/workflows/{os.environ['WORKFLOW_ID']}/runs?head_sha={os.environ['HEAD_SHA']}"
    )
    for r in (r for page in runs for r in page["workflow_runs"]):
        if str(r["id"]) != run_id:
            prior += [j for page in api_json(f"repos/{repo}/actions/runs/{r['id']}/jobs") for j in page["jobs"]]

    for job in failed:
        name = job["name"]
        if failed_before_on_sha(name, prior):
            print(f"skip {name}: already failed on this head SHA in another run")
            continue
        text = ""
        if name not in flaky:
            ann = gh("api", f"repos/{repo}/check-runs/{job['id']}/annotations", check=False)
            logs = gh("api", f"repos/{repo}/actions/jobs/{job['id']}/logs", check=False)
            text = ann + "\n" + logs
        kind = classify(job, flaky, text)
        if kind is None:
            print(f"skip {name}: deterministic failure")
            continue
        print(f"rerun {name}: classified {kind}")
        if not dry:
            gh("api", "-X", "POST", f"repos/{repo}/actions/jobs/{job['id']}/rerun")
    return 0


if __name__ == "__main__":
    sys.exit(main())
