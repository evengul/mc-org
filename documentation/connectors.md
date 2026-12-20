# Production connectors: Neon, Fly and Axiom

The owner's claude.ai account has MCP connectors for Neon, Fly.io and Axiom. An agent session
(local or cloud) reaches production through them, with no CLI installed and no token in the
container. This file says what each one is granted, what it is for here, and what stays on a
CLI. Grants and behaviour measured 2026-12-08.

## Neon

**Grant:** every project the account can reach, in **write mode**, destructive tools included.
The account sees two organizations (Seam, `org-autumn-shadow-89948856`, and an unrelated one),
so `list_projects` needs `org_id`. Always pass `project_id` `sweet-dust-00910797`.
`master` (`br-sweet-base-a241rhcz`) is its **default** branch.

**The trap:** the SQL tools (`run_sql`, `run_sql_transaction`, `explain_sql_statement`,
`inspect_database`, `list_slow_queries`, `get_connection_string`) treat an omitted `branch_id`
as the default branch. Leaving it out runs against production.

Nothing on Neon's side stops a mistake. The protected-branch flag would block a reset or a
delete of master, but the project's plan does not include it (`update_branch protected=true`
answers HTTP 422). The guard is ours: `.claude/hooks/guard-neon-master-mcp.sh`, the MCP twin
of the Bash guard `guard-neon-master.sh`:

| Call | Result |
|------|--------|
| A credential for master: `get_connection_string`, `reset_postgres_role_password`, the `connection_uri` API | refused |
| Any other non-read tool whose arguments name master: `reset_from_parent`, `delete_branch`, `update_branch`, `complete_database_migration` onto master, endpoint changes, a write `call_api` | refused |
| A SQL tool aimed at master, by id or by leaving `branch_id` out | the owner is asked, with the SQL in the prompt |
| Reads (`list_*`, `describe_*`, `get_*`, search, logs, consumption), `create_branch`, `create_snapshot`, `prepare_*`, `compare_database_schema` | allowed |
| Anything aimed at a branch that is not master (`wt/*`, preview branches) | allowed |

A deliberate change to master is the owner's, in the Neon console. Tests:
`bash .claude/hooks/tests/guard-neon-master-mcp.test.sh`.

**Uses:**
- **A worktree's own database:** `list_branches` with `search: "wt/<git-branch>"` gives its
  `br-…` id, then `run_sql` with that `branch_id`. No `local.env` sourcing, no password in the
  transcript. `psql` with `local.env` still works and is what the scripts use.
- **Which database am I on:** `list_branches` / `describe_branch` show each branch's id and
  parent; `list_branch_computes` gives a branch's `ep-…` host, to compare with `local.env`'s
  `DB_URL`. Unlike `neonctl connection-string`, none of these mints a password.
- **Is a migration safe on production's data:** `prepare_database_migration` runs it on a
  temporary child of master, and `run_sql` on that child's `branch_id` inspects the result.
  Finish with `complete_database_migration` and **`apply_changes: false`**, which only deletes
  the child. Applying is refused by the hook anyway: migrations reach master through Flyway on
  deploy, never through this tool.
- **Schema drift** between a worktree branch and master: `compare_database_schema`.
- **Load:** `get_branch_consumption` (active and compute time). `list_slow_queries` on master
  is SQL on production, so the owner is asked.

## Fly.io

**Grant:** the apps `mcorg` and `mcorg-log-shipper`: Machines read and write, secrets read and
write, volumes read and write, certificates and IPs read. Also Sprites (name prefix `mcp-`, at
most 3), which Seam does not use. **Not granted:** sensitive Machine reads (configuration,
metadata, processes) and `exec_machine_command`.

The server has **no tools for logs or deploys.** Logs are Axiom's (below). Deploys stay in CI.

Fly's app tools are loaded when the session starts. A session that lists only `*_sprite` and
`checkpoint_*` tools started before the grant, and a new session fixes it.

**Uses:**
- **State of the web machines and the ingest:** `list_machines` / `get_machine` for app
  `mcorg`, and `list_machine_events` for a machine's starts, stops and exit codes. This replaces
  `flyctl machine status <ingest-scheduler id>` in [logging.md](logging.md), "Alerts".
- **Does a secret exist, and did it change:** `list_app_secrets` / `get_app_secret` give names,
  digests and timestamps, never values.
- **Writes are production actions.** `stop_machine`, `restart_machine`, `update_machine` and
  `set_app_secret` act on the live app at once. Use them only when the owner asks, naming the
  target. On 2026-12-08 the owner tightened the connector's own settings for machine
  stop/start and secrets, after the grant above was read. A session started after that has
  the new limits, so expect those tools to be missing or to ask first. `get_fly_context`
  shows the OAuth grant, not those settings. Whether `set_app_secret` restarts the machine, the way `flyctl secrets set` without
  `--stage` does, has not been measured. Until it is, rotations follow the `flyctl` steps in
  [rate-limiting.md](rate-limiting.md) and [logging.md](logging.md).

## Axiom

**Grant:** the org `mcorg` (EU edge). The dataset is **`mcorg`**: the web app, the ingest
machines and Fly's own lines about them, plus `fly-metrics`. [logging.md](logging.md)
describes the shipper, the 30-day retention and the monitors.

**The fields that matter** (`getDatasetFields` lists all of them):
- `message`: the whole line. The app's own level is part of the text (`  INFO  `, `  WARN  `,
  `  ERROR  `), so filter with `message has_cs " ERROR "`.
- `log.level`: **Fly's** level for the line, not the app's. `error` there is a Fly
  platform line, almost always `Health check 'servicecheck-00-http-8080' … has failed`.
- `fly.app.process_group`: `app` for web machines, empty for the ingest. Filter on `message`,
  never on the empty value.
- `source == "fly-metrics"`: metric rows (`metric`, `value`), used by the CPU monitors.

**Measured noise:** every machine start fails one health check while the JVM boots. In the 24 h
to 2026-12-08 21:00 there were 52 such lines against 48 starts of the single web machine, for 45
deploys. A health-check line right after `Application started` is normal. One that repeats on a
machine that has been up for minutes is not.

**`fly.app.instance` is the machine, not "a web machine".** A replaced machine gets a new id, so
`dcount` of instances over a day overstates how many run at once: 2 on 2026-12-08, one replacing
the other at 12:55. `list_machines` gives the current number.

**Uses:**
- Anything a log line can answer: errors, request cost (`sql= db_ms= plans=`, see
  [request-cost.md](request-cost.md)), ingest runs, webhook delivery.
- `checkMonitors` for the eight monitors and their open alerts.
- The production check after a deploy, in the `levering` skill, `lever` step 5.

Keep the time range as narrow as the question. Queries cost GB-hours, and each result ends with
the remaining budget.

## Still on a CLI, and why

| CLI | Where | Why it stays |
|-----|-------|--------------|
| `flyctl deploy`, `flyctl` in `dev.yml` / `prod.yml` / `cleanup-dev.yml` | CI | CI has no MCP, and Fly's MCP cannot deploy |
| `flyctl deploy` for the log shipper | by hand, [logging.md](logging.md) | no deploy tool |
| `flyctl logs -a mcorg --no-tail` | [logging.md](logging.md) | the fallback for when Axiom or its connector is down, so it must not depend on either |
| `flyctl secrets set` | [rate-limiting.md](rate-limiting.md), [logging.md](logging.md) | until `set_app_secret`'s restart behaviour is measured |
| `fly machine run` | `webapp/scripts/ingest-machine.sh` | run by a person, and reads `fly.toml` |
| `neonctl` | `worktree-db.sh`, `worktree-db-cleanup.sh` | run by hooks (`EnterWorktree`/`ExitWorktree`), and a hook cannot call an MCP tool |
| `psql` | localhost Docker DB, `cloud-setup.sh`, `worktree-db.sh` seeding | a local database, or a script |
