#!/usr/bin/env bash
# Delete Neon worktree branches (wt/*).
#
#   bash webapp/scripts/worktree-db-cleanup.sh            # delete the branch for the current worktree
#   bash webapp/scripts/worktree-db-cleanup.sh wt/foo     # delete a named branch
#   bash webapp/scripts/worktree-db-cleanup.sh --prune    # delete every wt/* with no matching git worktree
#
# Runs automatically (--prune) via the ExitWorktree PostToolUse hook, which
# reconciles live Neon wt/* branches against `git worktree list` and removes
# the orphans.

set -euo pipefail

NEON_PROJECT_ID="sweet-dust-00910797"

# Run git commands from the directory the script physically lives in (the main
# checkout), so prune works even when the just-removed worktree was the cwd.
cd "$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

list_wt_branches() {
  neonctl branches list --project-id "$NEON_PROJECT_ID" --output json \
    | python3 -c 'import sys,json
d=json.load(sys.stdin)
for b in (d if isinstance(d,list) else d.get("branches",[])):
    if b.get("name","").startswith("wt/"): print(b["name"])'
}

delete_branch() {
  echo "worktree-db-cleanup: deleting Neon branch $1..."
  neonctl branches delete "$1" --project-id "$NEON_PROJECT_ID" --force >/dev/null
}

# The branch a detached worktree is really on, or nothing. A rebase or bisect detaches HEAD, so
# the porcelain record says "detached" and names no branch; git keeps the original branch in the
# worktree's own git dir until the operation ends. A rebase started from a detached HEAD writes
# the literal "detached HEAD" there, which is no branch at all.
detached_branch() {
  local gitdir name=""
  gitdir="$(git -C "$1" rev-parse --absolute-git-dir 2>/dev/null)" || return 0
  if [ -f "$gitdir/rebase-merge/head-name" ]; then
    name="$(cat "$gitdir/rebase-merge/head-name" 2>/dev/null || true)"
  elif [ -f "$gitdir/rebase-apply/head-name" ]; then
    name="$(cat "$gitdir/rebase-apply/head-name" 2>/dev/null || true)"
  elif [ -f "$gitdir/BISECT_START" ]; then
    name="$(cat "$gitdir/BISECT_START" 2>/dev/null || true)"
  fi
  name="${name#refs/heads/}"
  # BISECT_START holds a commit id when the bisect began detached; that is no branch either.
  if [ -n "$name" ] && [ "$name" != "detached HEAD" ] \
      && git -C "$1" show-ref --verify --quiet "refs/heads/$name"; then
    printf '%s\n' "$name"
  fi
}

# Every name a live worktree's Neon branch can carry, one per line. Exits non-zero, after naming
# each one, when a worktree still on disk has a branch that cannot be determined.
#
# --porcelain, not the human format. `git worktree list` appends annotations *after* the
# bracketed branch ("[branch] locked", "[branch] prunable"), which a bracket-stripping sed
# leaves on the line — so an exact-line match against the branch name fails and the worktree
# reads as an orphan. That deleted a live locked worktree's database once.
#
# Records, not lines: a worktree in the middle of a rebase or bisect prints "detached" instead
# of a branch line, and a line-wise sed simply missed it. That deleted the database of a
# worktree rebasing onto master on 2026-11-29 (MCO-710).
#
# The directory name counts too (worktree-<dir> for EnterWorktree, claude/<dir> for the desktop
# app), because the Neon branch is named once, at provisioning: a branch renamed afterwards
# still matches through the directory it was created in (MCO-518).
active_names() {
  local path="" branch="" detached=0 line unknown=0 main=""
  flush() {
    [ -z "$path" ] && return 0
    # The first record is the main checkout. Its database is the localhost Docker one, never a
    # wt/* branch, so it has nothing to protect and must not block a prune by being detached.
    if [ -z "$main" ]; then main="$path"; path=""; branch=""; detached=0; return 0; fi
    # A named branch is kept even when the directory is gone: a `locked` worktree on unmounted
    # media still points at its database, and a `prunable` one is git's to prune first.
    [ -n "$branch" ] && printf '%s\n' "$branch"
    # Only a directory on disk can be inspected; a detached record without one claims nothing
    # and must not block every prune until someone runs `git worktree prune`.
    if [ -d "$path" ]; then
      local dir; dir="$(basename "$path")"
      printf 'worktree-%s\nclaude/%s\n' "$dir" "$dir"
      if [ "$detached" = 1 ]; then
        branch="$(detached_branch "$path")"
        if [ -n "$branch" ]; then
          printf '%s\n' "$branch"
        else
          echo "worktree-db-cleanup: cannot tell which branch $path is on (detached HEAD, no rebase or bisect in progress)." >&2
          unknown=1
        fi
      fi
    fi
    path=""; branch=""; detached=0
  }
  # Captured, not streamed: this runs where set -e is off, and a failed `git worktree list` read
  # through a process substitution would look like a repository with no worktrees — every wt/*
  # branch an orphan.
  local porcelain
  if ! porcelain="$(git worktree list --porcelain)" || [ -z "$porcelain" ]; then
    echo "worktree-db-cleanup: git worktree list failed." >&2
    return 1
  fi
  while IFS= read -r line; do
    case "$line" in
      "worktree "*) flush; path="${line#worktree }" ;;
      "branch refs/heads/"*) branch="${line#branch refs/heads/}" ;;
      detached) detached=1 ;;
    esac
  done <<<"$porcelain"
  flush
  return "$unknown"
}

prune() {
  local active nb wt orphans=0
  if ! active="$(active_names)"; then
    echo "worktree-db-cleanup: deleting nothing this run: the live worktrees could not all be named." >&2
    echo "worktree-db-cleanup: fix what is named above (check a detached worktree out on its branch, or finish its rebase/bisect), then prune again." >&2
    return 0
  fi
  while IFS= read -r nb; do
    [ -z "$nb" ] && continue
    wt="${nb#wt/}"
    if ! grep -qxF "$wt" <<<"$active"; then
      delete_branch "$nb"; orphans=$((orphans + 1))
    fi
  done < <(list_wt_branches)
  echo "worktree-db-cleanup: pruned ${orphans} orphaned branch(es)."
}

case "${1:-}" in
  --prune) prune ;;
  "")
    branch="wt/$(git branch --show-current)"
    delete_branch "$branch"
    ;;
  *) delete_branch "$1" ;;
esac
