#!/usr/bin/env bash
# Tests for guard-neon-master-mcp.sh: which Neon MCP calls are denied, asked about, or allowed.
# Feeds the hook the PreToolUse JSON Claude Code would, and reads its exit code and stdout.
#
#   bash .claude/hooks/tests/guard-neon-master-mcp.test.sh
set -uo pipefail

HOOKS="$(cd "$(dirname "$0")/.." && pwd)"
HOOK="$HOOKS/guard-neon-master-mcp.sh"
. "$HOOKS/neon-master.env"
M="$NEON_MASTER_BRANCH_ID"; EP="$NEON_MASTER_ENDPOINT"; P="$NEON_MASTER_PROJECT"
WT="br-billowing-lake-a2smp83t"   # any non-master branch id
FAILURES=0

# expect <deny|ask|allow> <description> <tool> <tool_input json>
expect() {
  local want="$1" what="$2" tool="$3" args="$4" out code got
  out=$(jq -n --arg t "mcp__Neon__$tool" --argjson a "$args" '{tool_name: $t, tool_input: $a}' \
        | bash "$HOOK" 2>/dev/null); code=$?
  if [ "$code" -eq 2 ]; then got=deny
  elif [ "$code" -eq 0 ] && printf '%s' "$out" | jq -e '.hookSpecificOutput.permissionDecision == "ask"' >/dev/null 2>&1; then got=ask
  elif [ "$code" -eq 0 ]; then got=allow
  else got="exit $code"; fi
  if [ "$got" = "$want" ]; then echo "ok:   $want  $what"
  else echo "FAIL: $what — wanted $want, got $got"; FAILURES=$((FAILURES + 1)); fi
}

# SQL: master explicitly, or by omission, is asked about; a worktree branch is not.
expect ask   "run_sql without branch_id (default branch = master)" run_sql "{\"project_id\":\"$P\",\"sql\":\"select 1\"}"
expect ask   "run_sql on master's id"                            run_sql "{\"project_id\":\"$P\",\"branch_id\":\"$M\",\"sql\":\"select 1\"}"
expect ask   "run_sql on master's compute"                       run_sql "{\"compute_id\":\"$EP\",\"branch_id\":\"$WT\",\"sql\":\"select 1\"}"
expect ask   "run_sql_transaction without branch_id"             run_sql_transaction "{\"sql_statements\":[\"delete from users\"]}"
expect ask   "list_slow_queries on the default branch"           list_slow_queries "{\"project_id\":\"$P\"}"
expect ask   "explain_sql_statement on master by name"           explain_sql_statement "{\"branch_id\":\"master\",\"sql\":\"select 1\"}"
expect allow "run_sql on a worktree branch"                      run_sql "{\"project_id\":\"$P\",\"branch_id\":\"$WT\",\"sql\":\"select 1\"}"
expect allow "run_sql_transaction on a worktree branch"          run_sql_transaction "{\"branch_id\":\"$WT\",\"sql_statements\":[\"select 1\"]}"

# Credentials for master are refused outright.
expect deny  "get_connection_string without branch_id"          get_connection_string "{\"project_id\":\"$P\"}"
expect deny  "get_connection_string for master"                  get_connection_string "{\"branch_id\":\"$M\"}"
expect allow "get_connection_string for a worktree branch"       get_connection_string "{\"branch_id\":\"$WT\"}"
expect deny  "reset_postgres_role_password on master"            reset_postgres_role_password "{\"branch_id\":\"$M\",\"role_name\":\"mcorg_owner\"}"
expect deny  "call_api connection_uri with no branch"            call_api "{\"method\":\"GET\",\"path\":\"/projects/$P/connection_uri\",\"query\":{\"database_name\":\"mcorg\"}}"
expect allow "call_api connection_uri for a worktree branch"     call_api "{\"method\":\"GET\",\"path\":\"/projects/$P/connection_uri\",\"query\":{\"branch_id\":\"$WT\"}}"

# Control-plane writes that name master are refused.
expect deny  "reset_from_parent on master"                       reset_from_parent "{\"branch_id\":\"$M\"}"
expect deny  "delete_branch master"                              delete_branch "{\"project_id\":\"$P\",\"branch_id\":\"$M\"}"
expect deny  "update_branch master"                              update_branch "{\"branch_id\":\"$M\",\"protected\":false}"
expect deny  "complete_database_migration onto master"           complete_database_migration "{\"migration_id\":\"x\",\"migration_sql\":\"drop table users\",\"database_name\":\"mcorg\",\"temporary_branch_id\":\"$WT\",\"parent_branch_id\":\"$M\"}"
expect deny  "complete_database_migration onto master, apply_changes omitted" complete_database_migration "{\"migration_id\":\"x\",\"migration_sql\":\"drop table users\",\"database_name\":\"mcorg\",\"temporary_branch_id\":\"$WT\",\"parent_branch_id\":\"$M\"}"
expect allow "complete_database_migration discarding (apply_changes false)" complete_database_migration "{\"migration_id\":\"x\",\"migration_sql\":\"drop table users\",\"database_name\":\"mcorg\",\"temporary_branch_id\":\"$WT\",\"parent_branch_id\":\"$M\",\"apply_changes\":false}"
expect deny  "suspend master's endpoint"                        suspend_postgres_endpoint "{\"endpoint_id\":\"$EP\"}"
expect deny  "call_api PATCH on master"                          call_api "{\"method\":\"PATCH\",\"path\":\"/projects/$P/branches/$M\",\"body\":{}}"
expect allow "call_api GET on master"                            call_api "{\"method\":\"GET\",\"path\":\"/projects/$P/branches/$M\"}"
expect ask   "call_api DELETE on the project"                    call_api "{\"method\":\"DELETE\",\"path\":\"/projects/$P\"}"
expect allow "delete_branch on a worktree branch"                delete_branch "{\"project_id\":\"$P\",\"branch_id\":\"$WT\"}"
expect allow "reset_from_parent on a worktree branch"            reset_from_parent "{\"branch_id\":\"$WT\"}"
expect ask   "an unknown write naming no branch"                 delete_project "{\"project_id\":\"$P\"}"

# Reads, forks and temporary-branch work pass, master or not.
expect allow "list_branches"                                     list_branches "{\"project_id\":\"$P\"}"
expect allow "describe_branch master"                            describe_branch "{\"branch_id\":\"$M\"}"
expect allow "get_database_tables on the default branch"         get_database_tables "{\"project_id\":\"$P\"}"
expect allow "describe_table_schema on master"                   describe_table_schema "{\"branch_id\":\"$M\",\"table_name\":\"users\"}"
expect allow "create_branch from master"                         create_branch "{\"project_id\":\"$P\",\"branch_name\":\"wt/x\"}"
expect allow "prepare_database_migration"                        prepare_database_migration "{\"project_id\":\"$P\",\"migration_sql\":\"alter table x add y int\"}"
expect allow "compare_database_schema"                           compare_database_schema "{\"branch_id\":\"$WT\"}"
expect allow "get_branch_consumption"                            get_branch_consumption "{\"branch_id\":\"$M\"}"

# The server's name does not matter (a claude.ai connector may be called something else).
out=$(jq -n --arg t "mcp__claude_ai_Neon__run_sql" '{tool_name: $t, tool_input: {sql: "select 1"}}' | bash "$HOOK" 2>/dev/null)
if printf '%s' "$out" | jq -e '.hookSpecificOutput.permissionDecision == "ask"' >/dev/null 2>&1; then echo "ok:   ask   another server name"
else echo "FAIL: another server name"; FAILURES=$((FAILURES + 1)); fi

echo
[ "$FAILURES" -eq 0 ] && echo "all passed" || { echo "$FAILURES failed"; exit 1; }
