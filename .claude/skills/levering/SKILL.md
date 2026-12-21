---
name: levering
description: >
  Seam's (mc-org) own answers for the `sak`, `lever` and `koordiner` skills
  from the Bas plugin, under the same step numbers: master, the worktree with
  its Neon branch, dev.yml and prod.yml, the production check in Axiom, and
  what a cloud session does instead. Read it when one of the three skills
  starts in this repo.
user-invocable: false
---

# Delivery in Seam (mc-org)

`sak` starts an issue, `lever` merges and cleans up, and `koordiner` runs
several in parallel. They come from the `bas` plugin (`evengul/bas`) and
apply to every repo. This file holds what only applies here, under the step
it belongs to. Where it says something else than the plugin, this file wins.

- The main branch is `master`. Merging to it deploys to production.
- Issue keys are `MCO-xxx`, and the area in Bas is `MCO`.
- In MCO an issue only reaches `done` from `verifying`. `Closes MCO-xxx` in a
  merged PR moves it to `verifying`; the owner moves it to `done`.
- Cloud session (`CLAUDE_CODE_REMOTE=true`): load the `cloud-session` skill.
  It maps `gh`, `EnterWorktree` and the Neon branch to what works in the
  container.

## sak

**Step 1.** `EnterWorktree` branches from `origin/master` and is safe even
when the main checkout is behind. It is the reading before it that hits the
local checkout.

**Step 4.** Before proposing a new model, read the migrations under
`webapp/mc-web/src/main/resources/db/migration/`, the routes, the domain
model in `mc-domain` and the integration tests. If the issue touches
`mc-engine` or `mc-data`, read their CLAUDE.md now, and say in the plan which
human checkpoint in CLAUDE.md ("Graph & Scoring") applies.

**Step 5.** The worktree name is `mco-xxx-short-name`. Wait for the hooks to
finish (Maven repo, Playwright shim, Neon branch, migrations, demo user;
about 90 s on a cold daemon) before running anything. If something is
missing afterwards, the `worktree-infrastructure` skill has the fixes.
Cloud session: the SessionStart hook has run `cloud-setup.sh`; if the work
needs Minecraft data, run `webapp/scripts/cloud-setup.sh --ingest` in the
background while you plan.

**Step 7.** Runtime check: `/verify`. Review, commit and PR: `commit`. For a
UI change, hand the owner a running app once `/verify` passes: start the dev
server (`run.sh`, on the worktree's own port), leave it up, and give the URL
and the page. If the change only shows with data the world lacks, add it to
the worktree's Neon branch first and say what you added. The owner pokes
through it, and that is the approval. In a cloud session the owner cannot
open localhost: hand over screenshots (`/verify` → cloud), and offer the
`preview` label on the PR.

## lever

**Step 0.** Commit and push per the `commit` skill. A stacked PR is rebased
with `--onto` by hand (`commit` → "Stacked PRs").

**Step 1.** The PR's Review section names the reviewed commit (`commit` →
step 3). No Review section and the change touches code: run that step now.

**Step 2.** Migrations live in `webapp/mc-web/src/main/resources/db/migration/`.
When both sides add one, the PR's version must be higher than every version
on master (rename the file; it hasn't run in production yet). Flyway doesn't
run out of order here, and a lower version fails `flyway:migrate` in the
deploy job.

One more case brings master in: nothing after the merge tests the
combination, because `prod.yml` only compiles before it deploys. If master
has gained commits touching `webapp/` since the PR's CI run started, bring
it in so CI tests them together:

```bash
gh run list --branch <branch> --workflow dev.yml --limit 1 --json createdAt,headSha
git log --oneline --since=<createdAt> origin/master -- webapp/
```

Commits that only touch docs or `.github/` don't count. After bringing
master in, run `cd webapp && mvn clean compile` before pushing.

**Step 3.** The workflow is `dev.yml`, and the gate is `compile / Compile`,
`Unit Tests` and `Integration Tests`. Follow it with `gh run watch` in
every desktop session: a session started from a suggestion card
(`spawn_task`) can't bind its PR, so Auto-fix and CI-monitor events never
come.

**Step 5.** `prod.yml` runs only when the merge touched its paths
(`webapp/*/src/main/**`, the POMs, `Dockerfile`, `fly.toml`). No run for the
merge commit within a minute, and the PR touched none of them: nothing
deploys. A red run means production may be on the old version, or half
deployed after the migration ran; report it at once with the failed step and
a proposed fix.

When two prod runs overlap, only the newer commit deploys. "Deploy app
skipped" (the guard found a newer commit) and "Deploy app cancelled" (a newer
run replaced it) are not failures (MCO-835). Check what production runs: the
Fly connector's `list_machines` for `mcorg` gives the image tag
`sha-<commit>`, and after `git fetch origin master` this prints nothing when
production is current:

```bash
bash webapp/scripts/newer-deploy-commit.sh <deployed commit> origin/master .github/workflows/prod.yml
```

A rollback is the owner's call:
`flyctl deploy --image ghcr.io/evengul/mc-org:sha-<old commit>` from
`webapp/`.

**Green is not proof that production is healthy.** About five minutes after
the run finishes, query Axiom from the run's `run_started_at` (not
`updated_at`: the machine restarts while the run is still going):

```
['mcorg']
| where message has_cs " ERROR " or message has_cs "Application started"
    or (['log.level'] == "error" and message !has_cs "Health check")
| extend kind = case(message has_cs "Application started", "start",
                     message has_cs " ERROR ", "app-error", "fly-error")
| summarize n = count(), sample = any(substring(message, 0, 200)) by kind, ['fly.app.process_group']
```

One `start` per web machine in group `app`; fewer means a machine didn't come
up. Report each `app-error` and `fly-error` with its sample line. Then
`checkMonitors`. Details in `documentation/connectors.md`.

**Step 6.** The issue goes to `verifying`, not `done`. Say in the report what
the owner should check in production before moving it to `done`.

**Step 7.** Stop the dev server this session started (`run.sh`).
`ExitWorktree` with `remove` runs hooks that prune the worktree's Neon branch
and its Playwright browser. A worktree the session didn't enter is removed
from the main checkout with `git worktree remove <path>` and
`git branch -D <branch>`, then
`bash webapp/scripts/worktree-db-cleanup.sh --prune` and
`bash ~/dev/claude-tools/playwright/worktree-playwright.sh --prune`.

**Step 8.** Don't run migrations from the main checkout. Production migrated
in the deploy job, and the main checkout's database is the owner's.

**Step 10.** Say whether `prod.yml` ran and went green, and the Axiom result
in one line ("production: 1 start, no errors in 5 min").

## koordiner

- Heavy: `EnterWorktree` (Maven, Neon branch, migrations), `mvn clean
  compile`, `./webapp/scripts/test.sh --database` (Testcontainers), the dev
  server and `playwright-cli`. Light: reading code, Bas, git.
- Cloud sessions can take an issue that needs Minecraft data only after
  `cloud-setup.sh --ingest`; say so in the brief.
