#!/bin/bash
# PreToolUse(mcp__*Neon*): the Neon MCP server's counterpart to guard-neon-master.sh.
#
# Why this exists
# ---------------
# The Neon MCP connection runs in write mode, and its SQL tools reach any branch with no
# shell command for the Bash guard to read. Worse, the SQL tools treat an omitted
# `branch_id` as "the default branch", and the default branch is master, so the easiest
# call to write is the one that hits production. Neon's protected-branch flag would at
# least stop a reset or delete, but the project's plan does not include it (HTTP 422,
# 2026-12-08). This hook is what stands in for it.
#
# Policy
# ------
#   deny  — a credential for master (get_connection_string, a reset password, the
#           connection_uri API), and any other non-read tool whose arguments name master
#           (reset_from_parent, delete_branch, update_branch, restore_snapshot,
#           complete_database_migration onto master, endpoint changes, a write call_api...).
#           A deliberate change to master goes through the Neon console, by the owner.
#   ask   — a SQL tool aimed at master (run_sql, run_sql_transaction, explain_sql_statement,
#           inspect_database, list_slow_queries), explicitly or by leaving branch_id out.
#           The owner sees the exact SQL in the permission prompt and decides; that prompt
#           is this hook's version of the Bash guard's SEAM_ALLOW_NEON_MASTER=1. A tool this
#           hook does not know, that names no branch or endpoint at all, is asked about too,
#           since it may resolve to the default branch.
#   allow — control-plane and schema reads (list_*, describe_*, get_* except credentials,
#           search, docs, logs, consumption), forking (create_branch, create_snapshot), the
#           prepare_* steps that work on a temporary child branch (and discarding one with
#           complete_database_migration apply_changes=false), and anything aimed at a
#           branch or endpoint that is not master (wt/*, preview branches).
#
# In auto mode a hook's "ask" goes to the permission prompt rather than the classifier
# (code.claude.com/docs/en/hooks). What "ask" does under bypassPermissions is not
# documented; the deny cases above do not depend on it.
#
# Master's identifiers live in neon-master.env, shared with the Bash guard.
#
# Tests: bash .claude/hooks/tests/guard-neon-master-mcp.test.sh
#
# Exit codes: 0 allows (or asks, via the JSON on stdout), 2 blocks and shows stderr to the model.

set -uo pipefail

. "$(dirname "$0")/neon-master.env"

input=$(cat)
tool_name=$(printf '%s' "$input" | jq -r '.tool_name // empty' 2>/dev/null)
[ -z "$tool_name" ] && exit 0
tool="${tool_name##*__}"   # mcp__Neon__run_sql -> run_sql, whatever the server is called
args=$(printf '%s' "$input" | jq -c '.tool_input // {}' 2>/dev/null)
[ -z "$args" ] && args='{}'

j() { printf '%s' "$args" | jq -r "$1" 2>/dev/null; }

# Does any argument, at any depth, name master by id, endpoint, or the literal name?
# (`|` binds looser than `or` in jq, hence the parentheses.)
mentions_master=$(printf '%s' "$args" | jq -r --arg b "$NEON_MASTER_BRANCH_ID" --arg e "$NEON_MASTER_ENDPOINT" '
  ([.. | strings | select(contains($b) or contains($e))] | length > 0)
  or ([.branch_id, .parent_branch_id] | index("master") != null)' 2>/dev/null)

# Does the call name any branch or endpoint at all? If not, Neon resolves it to the default.
names_a_target=$(printf '%s' "$args" | jq -r '
  [.. | strings | select(test("^br-|^ep-|/br-|/ep-"))] | length > 0' 2>/dev/null)

# Fail closed: arguments this hook cannot read are not arguments it can vouch for.
if [[ ! "$mentions_master" =~ ^(true|false)$ || ! "$names_a_target" =~ ^(true|false)$ ]]; then
  echo "Blocked: guard-neon-master-mcp.sh could not parse the arguments of $tool_name." >&2
  exit 2
fi

# A SQL-style tool lands on master when it names master, or names no branch (and no
# compute of another branch).
sql_targets_master() {
  [ "$mentions_master" = "true" ] && return 0
  [ -z "$(j '.branch_id // empty')" ] && [ -z "$(j '.compute_id // empty')" ]
}

deny() {
  cat >&2 <<EOF
Blocked: this Neon MCP call ($tool) touches the **master** branch — $1.

master is the production-backed database and the project's default branch: a Neon SQL
tool called without branch_id lands on it. Neon's protected-branch flag is not available
on this plan, so this hook is the only thing between an agent and a reset, delete or
credential for production.

If you meant a worktree or preview branch, pass its br-... id explicitly
(list_branches with search "wt/<branch>" finds it).

A deliberate change to master is the owner's to make, in the Neon console.
EOF
  exit 2
}

ask() {
  jq -n --arg r "Neon MCP: $tool on the production master branch — $1. Read the arguments before allowing." \
    '{hookSpecificOutput: {hookEventName: "PreToolUse", permissionDecision: "ask", permissionDecisionReason: $r}}'
  exit 0
}

case "$tool" in
  get_connection_string|reset_postgres_role_password)
    sql_targets_master && deny "it would hand out a password for master"
    exit 0 ;;

  run_sql|run_sql_transaction|explain_sql_statement|inspect_database|list_slow_queries)
    if sql_targets_master; then
      if [ "$mentions_master" = "true" ]; then ask "it names master"
      else ask "no branch_id, so it runs on the default branch, which is master"; fi
    fi
    exit 0 ;;

  complete_database_migration)
    # apply_changes false only deletes the temporary child prepare_database_migration made.
    [ "$(j '.apply_changes')" = "false" ] && exit 0
    [ "$mentions_master" = "true" ] && deny "it would apply a migration to master; migrations reach master through Flyway on deploy"
    exit 0 ;;

  call_api)
    path=$(j '.path // ""'); method=$(j '.method // "GET"' | tr '[:lower:]' '[:upper:]')
    if [[ "$path" == *connection_uri* ]]; then
      qb=$(j '.query.branch_id // empty')
      { [ -z "$qb" ] || [ "$qb" = "$NEON_MASTER_BRANCH_ID" ] || [ "$mentions_master" = "true" ]; } \
        && deny "the connection_uri endpoint hands out a password for master"
      exit 0
    fi
    [ "$method" = "GET" ] && exit 0
    [ "$mentions_master" = "true" ] && deny "a $method to the Neon API that names master"
    [ "$names_a_target" = "true" ] && exit 0
    ask "a $method to the Neon API that names no branch, so it may act on the project or its default branch" ;;

  list_*|search*|describe_*|get_*|count_projects|fetch|query_logs|query_loki_logs|send_feedback \
  |create_branch|create_snapshot|prepare_database_migration|prepare_query_tuning|compare_database_schema)
    exit 0 ;;   # reads, forks, and temporary-branch work; get_connection_string is above

  *)
    [ "$mentions_master" = "true" ] && deny "its arguments name master"
    [ "$names_a_target" = "true" ] && exit 0
    ask "it names no branch or endpoint, so it may act on the project or its default branch (master)" ;;
esac
