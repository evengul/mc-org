#!/usr/bin/env bash
#
# Prints the newest commit after <sha> on <ref> that touches the workflow's `on.push.paths`,
# or nothing when there is none. prod.yml's `guard` job uses it to skip a deploy that a newer
# commit's own run will supersede (MCO-835).
#
# Why: prod.yml's deploy job holds `concurrency: deploy-group`, and runs take the group in the
# order their compiles finish, not in commit order. On 2026-12-09 PR 679 (older) deployed on
# top of PR 680 (newer) because its compile finished 17 s later. Matching on the paths filter,
# not on "am I master's HEAD", matters: a later docs-only commit starts no run, so a HEAD check
# would skip the only deploy.
#
#   bash webapp/scripts/newer-deploy-commit.sh <sha> <ref> <workflow.yml>
#
# Exits 2 when the paths list cannot be read: an empty pathspec matches every commit, which
# would skip deploys that should run.
set -euo pipefail

if [[ $# -ne 3 ]]; then
  echo "usage: $0 <sha> <ref> <workflow.yml>" >&2
  exit 2
fi
sha="$1" ref="$2" workflow="$3"

# The list items directly under `paths:`, read until the first line that isn't one. The
# workflow has a single `paths:` key (on.push); a second one would need a real YAML parser.
mapfile -t pathspecs < <(
  awk '
    /^    paths:[[:space:]]*$/ { inside = 1; next }
    inside && /^      - / { sub(/^      - /, ""); sub(/[[:space:]]+#.*$/, ""); print ":(glob)" $0; next }
    inside { exit }
  ' "$workflow"
)

if [[ ${#pathspecs[@]} -eq 0 ]]; then
  echo "No on.push.paths found in $workflow" >&2
  exit 2
fi

git log -1 --format=%H "$sha..$ref" -- "${pathspecs[@]}"
