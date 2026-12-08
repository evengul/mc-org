#!/usr/bin/env bash
set -euo pipefail

# Runs the Minecraft data ingestion locally — the same pipeline the Fly machine
# (ingest-machine.sh) runs in production, but against your local/worktree DB.
# Invokes app.mcorg.cli.IngestServerFilesKt once and exits. Ledger-driven and
# idempotent: only new/changed versions are downloaded and stored.

if [[ -z "${JAVA_HOME:-}" ]]; then
    echo "Error: JAVA_HOME is not set"
    exit 1
fi

SCRIPT_DIR="$(dirname "$0")"
WEBAPP_DIR="$SCRIPT_DIR/.."
ENV_FILE="$WEBAPP_DIR/local.env"

if [[ ! -f "$ENV_FILE" ]]; then
    echo "Environment file not found: $ENV_FILE"
    echo "Run ./scripts/run.sh once to seed it, or copy local.env.example."
    exit 1
fi

set -a
source "$ENV_FILE"
set +a

. "$SCRIPT_DIR/lib/build.sh"
cd "$WEBAPP_DIR"
seam_wait_for_cloud_setup
# `install`, not `compile`: the run below is `-pl mc-web`, which resolves sibling modules
# (mc-data, mc-engine, ...) from ~/.m2 rather than the reactor. With a bare `compile` an
# extraction change lands in mc-data/target/classes, is never installed, and the ingest
# silently runs the *previous* extraction code — looking like the change had no effect.
# seam_install skips only when nothing it builds from changed since the last install (MCO-658).
seam_install

# The ingest holds session advisory lock 7331 for the whole run, so a worktree's
# pooled Neon URL is swapped for the direct endpoint, as the deployed scheduler
# uses (MCO-348). A no-op on localhost.
DB_URL="${DB_URL/-pooler./.}"

echo "Ingesting Minecraft server data into ${DB_URL%%\?*} ..."
exec mvn -pl mc-web exec:java@ingest-server-files
