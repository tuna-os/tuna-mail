#!/usr/bin/env bash
# Tests for tools/tunamail/check-unreleased-fixes.sh. Builds throwaway git repositories with dated
# commits and release tags, and runs the script in them with the real release check and a stand-in
# for gh that applies the script's own --jq filter to a made-up list of releases. The release
# check's query for labelled pull requests reads a made-up answer from a file, not the GitHub API.
#
# Usage: tools/tunamail/test-check-unreleased-fixes.sh <release-check>
# <release-check> is check_unreleased_security_fixes.py from tuna-os/gtk-office-suite
# (tools/release), at the commit pinned in .github/workflows/tunamail-unreleased-fixes.yml.
# Needs git, jq and python3.
set -uo pipefail

here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
script="$here/check-unreleased-fixes.sh"
release_check=$(realpath -e -- "${1:?usage: test-check-unreleased-fixes.sh <path to check_unreleased_security_fixes.py>}") || exit 2
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT

failures=0
out=""
status=0
repo="$tmp/repo"

# $RELEASES holds one page of the releases API per line. Like gh, only --paginate reads past the
# first page.
mkdir "$tmp/bin"
cat > "$tmp/bin/gh" <<'STUB'
#!/usr/bin/env bash
set -euo pipefail
[ "$1" = api ] || { echo "unexpected gh $1" >&2; exit 2; }
shift
pages=1 filter=. endpoint=""
while [ $# -gt 0 ]; do
    case $1 in
        --paginate) pages='$' ;;
        --jq) filter=$2; shift ;;
        *) endpoint=$1 ;;
    esac
    shift
done
[ "$endpoint" = "repos/example/mail/releases?per_page=100" ] || { echo "HTTP 404: $endpoint" >&2; exit 1; }
[ -f "$RELEASES" ] || { echo "HTTP 502" >&2; exit 1; }
sed -n "1,${pages}p" "$RELEASES" | jq -r "$filter"
STUB
chmod +x "$tmp/bin/gh"

# commit <days ago> <path> <title>
commit() {
    local date
    date="@$(($(date +%s) - $1 * 86400)) +0000"
    mkdir -p "$(dirname "$repo/$2")"
    echo "$3" >> "$repo/$2"
    git -C "$repo" add -A
    GIT_AUTHOR_DATE=$date GIT_COMMITTER_DATE=$date git -C "$repo" commit -q -m "$3"
}

# new_repo: a repository whose only commit, 40 days old, is tagged and published as v0.1.0.
new_repo() {
    rm -rf "$repo"
    git init -q -b main "$repo"
    git -C "$repo" config user.email test@example.invalid
    git -C "$repo" config user.name test
    git -C "$repo" config commit.gpgsign false
    git -C "$repo" config tag.gpgsign false
    commit 40 app-tunamail/App.kt "feat: first version"
    git -C "$repo" tag tunamail-v0.1.0
    releases "$(release tunamail-v0.1.0)"
    pulls
}

# pulls <pull request>...: the merged pull requests GitHub reports, as one page of the answer.
pulls() {
    printf '%s\n' "$@" | jq -s '{data: {repository: {pullRequests:
        {pageInfo: {hasNextPage: false, endCursor: null}, nodes: map(select(. != null))}}}}' \
        > "$tmp/pulls"
}

# pull <label> [issue label]: a pull request merged just now as the last commit, with that label,
# that closed an issue with the other label.
pull() {
    jq -cn --arg sha "$(git -C "$repo" rev-parse HEAD)" --arg label "$1" --arg issue "${2:-}" \
        --arg now "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
        'def labels($name): {nodes: (if $name == "" then [] else [{name: $name}] end)};
        {updatedAt: $now, mergeCommit: {oid: $sha}, labels: labels($label),
         closingIssuesReferences: {nodes: [{labels: labels($issue)}]}}'
}

# release <tag> [draft|prerelease]: one release as the API lists it.
release() {
    jq -cn --arg tag "$1" --arg kind "${2:-}" \
        '{tag_name: $tag, draft: ($kind == "draft"), prerelease: ($kind == "prerelease")}'
}

# releases <release>...: the releases that exist, all on one page. add_page adds another.
releases() {
    : > "$tmp/releases"
    add_page "$@"
}

add_page() {
    printf '%s\n' "$@" | jq -cs . >> "$tmp/releases"
}

run_check() {
    # GITHUB_REPOSITORY is unset so that the script has to name the repository from GH_REPO.
    out=$(cd "$repo" && unset GITHUB_REPOSITORY && PATH="$tmp/bin:$PATH" RELEASES="$tmp/releases" \
        GH_REPO=example/mail GH_TOKEN=made-up GITHUB_GRAPHQL_URL="file://$tmp/pulls" \
        "$script" "$release_check" 2>&1)
    status=$?
}

expect() {
    local name=$1 want_status=$2 want_text=$3
    if [ "$status" -ne "$want_status" ] || ! grep -qF -- "$want_text" <<<"$out"; then
        echo "FAIL: $name (exit $status, wanted $want_status; wanted output to contain: $want_text)"
        echo "    ${out//$'\n'/$'\n    '}"
        failures=$((failures + 1))
    else
        echo "ok: $name"
    fi
}

none="no security fix is waiting for a release after tunamail-v0.1.0"

# The 7-day limit.
new_repo
run_check
expect "nothing after the release passes" 0 "$none"

new_repo
commit 8 backend/Fix.kt "fix(security): old fix"
run_check
expect "a fix older than 7 days fails" 1 "fix(security): old fix"

new_repo
commit 6 backend/Fix.kt "fix(security): new fix"
run_check
expect "a fix newer than 7 days passes and is listed" 0 "fix(security): new fix"

# Which release is measured against. In each case v0.2.0 is tagged and carries an 8-day-old fix.
tagged_fix() {
    new_repo
    commit 8 backend/Fix.kt "fix(security): old fix"
    git -C "$repo" tag tunamail-v0.2.0
}

tagged_fix
run_check
expect "a newer tag without a release does not count" 1 "Latest published release: tunamail-v0.1.0"

for kind in draft prerelease; do
    tagged_fix
    releases "$(release tunamail-v0.2.0 "$kind")" "$(release tunamail-v0.1.0)"
    run_check
    expect "a newer $kind does not count" 1 "Latest published release: tunamail-v0.1.0"
done

tagged_fix
releases "$(release tunamail-v0.2.0)" "$(release tunamail-v0.1.0)"
run_check
expect "a published release that carries the fix passes" 0 "after tunamail-v0.2.0"

tagged_fix
git -C "$repo" tag tunamail-v0.10.0
git -C "$repo" tag tunamail-v0.9.0 tunamail-v0.1.0
releases "$(release tunamail-v0.9.0)" "$(release tunamail-v0.10.0)" "$(release tunamail-v0.1.0)"
run_check
expect "versions are compared as numbers" 0 "after tunamail-v0.10.0"

tagged_fix
releases "$(release tunamail-v0.1.0)"
add_page "$(release tunamail-v0.2.0)"
run_check
expect "releases past the first page are read" 0 "after tunamail-v0.2.0"

tagged_fix
releases "$(release THUNDERBIRD_99_0)" "$(release tunamail-v9.0.0-rc1)" "$(release tunamail-v0.1.0)"
run_check
expect "tags that are not a Tuna Mail version are ignored" 1 "Latest published release: tunamail-v0.1.0"

# A check that has nothing to measure against must not pass.
new_repo
releases "$(release tunamail-v0.1.0 draft)"
run_check
expect "no published release fails" 1 "No published Tuna Mail release found"

new_repo
rm "$tmp/releases"
run_check
expect "a releases list that cannot be read fails" 1 "HTTP 502"

new_repo
git -C "$repo" tag -d tunamail-v0.1.0 > /dev/null
run_check
expect "a clone without the release's tag fails" 2 "contains no tag"

# Which commits count as a security fix in the app.
for title in "fix(deps): move a library (CVE-2026-0001)" "build(tunamail): bump an SDK (GHSA-abcd)" "deps: CVE-2026-0001"; do
    new_repo
    commit 8 gradle/libs.versions.toml "$title"
    run_check
    expect "counted: $title" 1 "$title"
done

for title in "fix(tuta): a plain fix" "docs: explain CVE-2026-0001"; do
    new_repo
    commit 30 backend/Fix.kt "$title"
    run_check
    expect "not counted: $title" 0 "$none"
done

for path in .github/workflows/a.yml docs/a.txt README.md backend/README.md app-k9mail/a.kt app-thunderbird/a.kt; do
    new_repo
    commit 30 "$path" "fix(security): not in the app"
    run_check
    expect "not counted: a fix only in $path" 0 "$none"
done

# A fix whose title does not say so counts by the security label.
new_repo
commit 8 backend/Fix.kt "fix(tuta): a plain fix"
pulls "$(pull security)"
run_check
expect "counted: a labelled pull request" 1 "fix(tuta): a plain fix"

new_repo
commit 8 backend/Fix.kt "fix(tuta): a plain fix"
pulls "$(pull "" security)"
run_check
expect "counted: a pull request that closed a labelled issue" 1 "fix(tuta): a plain fix"

new_repo
commit 8 backend/Fix.kt "fix(tuta): a plain fix"
pulls "$(pull bug bug)"
run_check
expect "not counted: a pull request with other labels" 0 "$none"

new_repo
commit 8 .github/workflows/a.yml "ci: a labelled workflow change"
pulls "$(pull security)"
run_check
expect "not counted: a labelled pull request only in .github" 0 "$none"

new_repo
commit 8 backend/Fix.kt "fix(tuta): a plain fix"
rm "$tmp/pulls"
run_check
expect "a labelled query that fails does not pass" 2 "GitHub query failed"

if [ "$failures" -ne 0 ]; then
    echo "$failures check(s) failed"
    exit 1
fi
echo "all check-unreleased-fixes tests passed"
