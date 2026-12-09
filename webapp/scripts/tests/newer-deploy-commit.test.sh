#!/usr/bin/env bash
# Tests for scripts/newer-deploy-commit.sh (MCO-835): which commit, if any, supersedes a deploy.
# Builds a throwaway repository whose workflow carries the real prod.yml paths filter, so a
# change to that filter is tested as it ships.
#
#   bash webapp/scripts/tests/newer-deploy-commit.test.sh
set -uo pipefail

HERE="$(cd "$(dirname "$0")/.." && pwd)"
SCRIPT="$HERE/newer-deploy-commit.sh"
PROD_YML="$HERE/../../.github/workflows/prod.yml"
REPO="$(mktemp -d)"
trap 'rm -rf "$REPO"' EXIT
FAILURES=0

fail() { echo "FAIL: $*"; FAILURES=$((FAILURES + 1)); }
pass() { echo "ok:   $*"; }

git -C "$REPO" init -q -b master
git -C "$REPO" config user.email test@example.invalid
git -C "$REPO" config user.name test
mkdir -p "$REPO/.github/workflows"
cp "$PROD_YML" "$REPO/.github/workflows/prod.yml"

# Commits one file and prints the new sha.
commit() {
    mkdir -p "$REPO/$(dirname "$1")"
    echo "$RANDOM" >> "$REPO/$1"
    git -C "$REPO" add -A && git -C "$REPO" commit -qm "$1"
    git -C "$REPO" rev-parse HEAD
}

# The script reads the repository it is run in, as the guard job does from its checkout.
newer() { (cd "$REPO" && bash "$SCRIPT" "$1" "$2" .github/workflows/prod.yml 2>/dev/null); }

expect() {
    local want="$1" got="$2" what="$3"
    if [[ "$got" == "$want" ]]; then pass "$what"; else fail "$what (want '${want:-nothing}', got '${got:-nothing}')"; fi
}

(cd "$REPO" && git commit -q --allow-empty -m root)
older="$(commit webapp/mc-web/src/main/kotlin/A.kt)"
docs="$(commit documentation/notes.md)"
expect "" "$(newer "$older" "$docs")" "a deploy followed only by a docs commit is still the newest"
expect "" "$(newer "$older" "$older")" "master's own HEAD has nothing newer"

newer_web="$(commit webapp/mc-web/src/main/kotlin/B.kt)"
expect "$newer_web" "$(newer "$older" "$newer_web")" "a newer src/main commit supersedes the older one"

pom="$(commit webapp/mc-engine/pom.xml)"
expect "$pom" "$(newer "$newer_web" "$pom")" "a module pom matches webapp/*/pom.xml"

tests_only="$(commit webapp/mc-web/src/test/kotlin/CTest.kt)"
expect "" "$(newer "$pom" "$tests_only")" "a test-only commit starts no run, so it supersedes nothing"

fly="$(commit webapp/fly.toml)"
last_docs="$(commit README.md)"
expect "$fly" "$(newer "$older" "$last_docs")" "the newest matching commit is named, not the first"

(cd "$REPO" && bash "$SCRIPT" "$older" "$fly" /dev/null >/dev/null 2>&1)
expect 2 "$?" "a workflow with no paths list exits 2 instead of matching every commit"

if [[ $FAILURES -gt 0 ]]; then
    echo "$FAILURES failure(s)"
    exit 1
fi
echo "all passed"
