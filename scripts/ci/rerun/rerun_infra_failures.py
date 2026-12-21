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

# Specific failure messages only. Generic substrings such as "the hosted
# runner", "runner lost" or "read timed out" match benign mentions and must
# not classify a deterministic log as infra. The lost-runner case is covered
# by the specific "lost communication with the server" message below.
INFRA_PATTERNS = (
    "the runner has received a shutdown signal",
    "lost communication with the server",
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
)

# An email client's own tests can fail with these messages, so they count only
# when the same or the previous line shows a tool fetching something.
CONNECTION_PATTERNS = ("connection timed out", "connection reset by peer")
FETCH_CONTEXT = (
    "curl: (",
    "unable to access",  # git
    "could not get",  # Gradle
    "could not download",  # Gradle
    "dial tcp",  # Go tools
    "read tcp",  # Go tools
)


def is_infra(text):
    low = text.lower()
    if any(p in low for p in INFRA_PATTERNS):
        return True
    previous = ""
    for line in low.splitlines():
        if any(p in line for p in CONNECTION_PATTERNS) and any(c in previous + "\n" + line for c in FETCH_CONTEXT):
            return True
        previous = line
    return False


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


LOG_TAIL_LINES = 100


def tail(text, n=LOG_TAIL_LINES):
    """Only the end of the log: where the failing step reports its error.
    Earlier output (passed steps, retried downloads) must not count."""
    return "\n".join(text.splitlines()[-n:])


def plan(unsuccessful, prior, flaky, fetch_annotations, fetch_logs):
    """Return (eligible, skipped) lists of unsuccessful job names."""
    eligible, skipped = [], []
    for job in unsuccessful:
        name = job["name"]
        if job.get("conclusion") != "failure":
            print(f"skip {name}: conclusion {job.get('conclusion')} is never rerun")
            skipped.append(name)
            continue
        if failed_before_on_sha(name, prior):
            print(f"skip {name}: already failed on this head SHA in another run")
            skipped.append(name)
            continue
        text = ""
        if name not in flaky:
            text = fetch_annotations(job) + "\n" + tail(fetch_logs(job))
        kind = classify(job, flaky, text)
        if kind is None:
            print(f"skip {name}: deterministic failure")
            skipped.append(name)
            continue
        print(f"rerun {name}: classified {kind}")
        eligible.append(name)
    return eligible, skipped


def check_run_id(job):
    """Return the check-run id parsed from job['check_run_url'], or None.

    The jobs API job id (job['id']) is not a check-run id; annotations
    must be fetched with the id from check_run_url.
    """
    url = job.get("check_run_url", "") or ""
    part = url.rstrip("/").rsplit("/", 1)[-1]
    return part if part.isdigit() else None


def should_rerun(eligible, skipped):
    """Return True when at least one failed job classified eligible.

    An eligible infra/flake job is recovered even when other failed jobs
    are deterministic. `skipped` stays explicit so call sites show the
    safety decision.
    """
    _ = skipped
    return bool(eligible)


def eligible_job_ids(failed, eligible):
    """Map eligible job names to Actions job ids, in plan order."""
    by_name = {}
    for job in failed:
        by_name.setdefault(job["name"], job["id"])
    return [by_name[name] for name in eligible if name in by_name]


def rerun_path(repo, run_id, job_ids, skipped):
    """Return the API path of the one rerun request a run accepts.

    The first rerun request puts the whole run back in progress, and GitHub
    rejects any further one. So rerun all unsuccessful jobs together, but only
    when every one of them is eligible; otherwise rerun just the first
    eligible job, because the API cannot rerun a chosen subset.
    """
    if skipped:
        return f"repos/{repo}/actions/jobs/{job_ids[0]}/rerun"
    return f"repos/{repo}/actions/runs/{run_id}/rerun-failed-jobs"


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
    # Everything rerun-failed-jobs could restart. plan() makes only
    # conclusion == failure eligible; timed_out, cancelled, ... are skipped.
    unsuccessful = [j for j in jobs if j.get("conclusion") not in ("success", "skipped", "neutral")]

    prior = []
    runs = api_json(
        f"repos/{repo}/actions/workflows/{os.environ['WORKFLOW_ID']}/runs?head_sha={os.environ['HEAD_SHA']}"
    )
    for r in (r for page in runs for r in page["workflow_runs"]):
        if str(r["id"]) != run_id:
            # filter=all: also count failures of attempts that a later attempt recovered.
            path = f"repos/{repo}/actions/runs/{r['id']}/jobs?filter=all"
            prior += [j for page in api_json(path) for j in page["jobs"]]

    def fetch_annotations(job):
        cid = check_run_id(job)
        if not cid:
            return ""
        return gh("api", f"repos/{repo}/check-runs/{cid}/annotations", check=False)

    def fetch_logs(job):
        return gh("api", f"repos/{repo}/actions/jobs/{job['id']}/logs", check=False)

    eligible, skipped = plan(unsuccessful, prior, flaky, fetch_annotations, fetch_logs)
    if not should_rerun(eligible, skipped):
        print("nothing to rerun")
        return 0
    if skipped and len(eligible) > 1:
        print(f"one rerun request per run; eligible but not rerun: {', '.join(eligible[1:])}")
    path = rerun_path(repo, run_id, eligible_job_ids(unsuccessful, eligible), skipped)
    print(f"{'dry run: ' if dry else ''}POST {path}")
    if not dry:
        gh("api", "-X", "POST", path)
    return 0


if __name__ == "__main__":
    sys.exit(main())
