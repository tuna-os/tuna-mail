#!/usr/bin/env bash
# Fail when a security fix has been on the checked-out branch for more than 7 days and the latest
# published Tuna Mail release does not carry it. Run daily by
# .github/workflows/tunamail-unreleased-fixes.yml, which says why and what to do when it fails.
#
# Usage: GH_REPO=<owner/name> tools/tunamail/check-unreleased-fixes.sh <release-check>
# <release-check> is check_unreleased_security_fixes.py from tuna-os/gtk-office-suite
# (tools/release). Needs gh and GH_TOKEN with a token that can read the releases, pull requests
# and issues, and the full history and tags.
set -euo pipefail

release_check=${1:?usage: check-unreleased-fixes.sh <path to check_unreleased_security_fixes.py>}

published=$(gh api --paginate "repos/${GH_REPO:?}/releases?per_page=100" --jq '.[]
  | select((.draft or .prerelease) | not) | .tag_name
  | select(test("^tunamail-v[0-9]+\\.[0-9]+\\.[0-9]+$"))')
latest=$(sort -V <<< "$published" | tail -n 1)
if [ -z "$latest" ]; then
    echo "::error::No published Tuna Mail release found, so there is nothing to measure against."
    exit 1
fi
echo "Latest published release: $latest"

# The exact tag, not tunamail-v*: a newer tag may still be waiting for approval.
#
# A fix counts when its title starts with fix(security), or starts with fix, deps or build and
# names an advisory (GHSA-, CVE-). Whatever its title, it also counts when its pull request, or an
# issue that the pull request closed, has the security label, or its message has a line
# "Security-Fix: yes".
#
# The APK is built from the whole tree, so every path counts except the ones a Tuna Mail release
# never ships: workflows, documentation and the two upstream apps.
python3 "$release_check" \
    --tag-pattern "$latest" \
    --github-label security --github-repo "$GH_REPO" \
    --subject '^(fix\(security\)|(fix|deps|build)(\([a-z0-9-]+\))?: .*(GHSA|CVE)-[0-9a-z])' \
    --path . \
    --path ':(exclude).github' --path ':(exclude)docs' --path ':(exclude)*.md' \
    --path ':(exclude)app-k9mail' --path ':(exclude)app-thunderbird'
