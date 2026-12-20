#!/usr/bin/env python3
"""Validate .github/flaky-jobs.yml: required fields, no expired entries, and
no required gate quarantined without a recorded maintainer decision.

Usage: check_flaky_jobs.py [path] [--today YYYY-MM-DD]
Stdlib only; parses the restricted YAML subset documented in the file header.
"""
import argparse
import datetime
import re
import sys

REQUIRED_FIELDS = ("job", "repo", "issue", "expires")


def _scalar(value):
    value = value.strip()
    if len(value) >= 2 and value[0] == value[-1] and value[0] in "\"'":
        return value[1:-1]
    return value


def parse(text):
    """Return the list of entries (dicts of str) from the flaky-jobs file."""
    entries = []
    current = None
    for raw in text.splitlines():
        line = raw.split(" #", 1)[0].rstrip() if " #" in raw else raw.rstrip()
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        if re.fullmatch(r"entries:\s*(\[\])?", line):
            continue
        m = re.fullmatch(r"\s*-\s+([A-Za-z_]+):\s*(.*)", line)
        if m:
            current = {m.group(1): _scalar(m.group(2))}
            entries.append(current)
            continue
        m = re.fullmatch(r"\s+([A-Za-z_]+):\s*(.*)", line)
        if m and current is not None:
            current[m.group(1)] = _scalar(m.group(2))
            continue
        raise ValueError(f"unsupported line: {raw!r}")
    return entries


def check(entries, today):
    errors = []
    for i, e in enumerate(entries, 1):
        name = e.get("job", f"#{i}")
        for f in REQUIRED_FIELDS:
            if not e.get(f):
                errors.append(f"{name}: missing field '{f}'")
        exp = e.get("expires")
        if exp:
            try:
                if datetime.date.fromisoformat(exp) < today:
                    errors.append(f"{name}: expired on {exp}; remove or re-justify")
            except ValueError:
                errors.append(f"{name}: invalid expires '{exp}' (want YYYY-MM-DD)")
        if e.get("required", "false").lower() == "true" and not e.get("maintainer_decision"):
            errors.append(f"{name}: required gate without maintainer_decision")
    return errors


def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument("path", nargs="?", default=".github/flaky-jobs.yml")
    p.add_argument("--today", type=datetime.date.fromisoformat, default=datetime.date.today())
    args = p.parse_args(argv)
    with open(args.path, encoding="utf-8") as fh:
        try:
            entries = parse(fh.read())
        except ValueError as exc:
            print(f"error: {exc}", file=sys.stderr)
            return 1
    errors = check(entries, args.today)
    for err in errors:
        print(f"error: {err}", file=sys.stderr)
    return 1 if errors else 0


if __name__ == "__main__":
    sys.exit(main())
