#!/usr/bin/env bash
set -euo pipefail

# ---------------------------------------------------------------------------
# Server-files ingestion as a Fly scheduled machine (MCO-171).
#
# Ingestion no longer runs inside the web process. Instead it runs as its own
# short-lived Fly machine that starts, runs the MCO-170 CLI entry point
# (app.mcorg.cli.IngestServerFilesKt) once, and exits. We reuse the EXACT image
# the web app is already running — the fat jar bundles the CLI class — and just
# override the Docker ENTRYPOINT to launch the ingestion main instead of Netty.
#
# Two modes:
#   --once       Run a single immediate ingestion and exit (smoke test against
#                prod). The machine is destroyed afterwards (--rm).
#   (default)    Create the recurring DAILY scheduled machine. Daily is safe and
#                free: MCO-168's SHA check makes an unchanged manifest a no-op,
#                and MCO-169's advisory lock makes overlapping runs no-ops.
#
# Prereqs: `fly auth login`, access to the `mcorg` app. Run from anywhere.
#
# Env/secrets: a machine created by `fly machine run` does NOT inherit fly.toml's
# [env] block, but it DOES inherit app-level secrets (DB_PASSWORD, JWT_SECRET,
# Microsoft secret). So we pass the non-secret config explicitly below; the DB
# password comes from the app secret automatically. Ingestion only actually
# needs DB_* + a network path to Mojang — the other config is set for parity and
# to silence AppConfig's non-fatal "missing config" logging.
# ---------------------------------------------------------------------------

APP="mcorg"
REGION="fra"
# Match the web container's heap ceiling; the original ENTRYPOINT's -Xmx is
# dropped when we override it, so set it here. Ingestion parses server jars.
#
# The machine is 2 GB (--vm-memory 2048 below, and in prod.yml's ingest-scheduler)
# because ingestion runs Mojang's data generator as a second JVM beside this one,
# capped at -Xmx512m and measured at <= 470 MB RSS (RunDataGeneratorStep, MCO-706).
#
# It is performance-1x, not shared (MCO-715). A shared CPU is held to 5 ms of
# every 80 ms once its burst balance runs out, 1/16 of a core, which took the
# data generator from ~8 s a version to 91-154 s and a full re-ingest past the
# CLI's 45-minute watchdog. Shared vCPUs split one quota, so more of them does
# not help. Billed per second while running. Keep in step with prod.yml's
# ingest-scheduler.
ENTRYPOINT_CMD="java -Xmx768m -cp /app/mcorg.jar app.mcorg.cli.IngestServerFilesKt"

# Non-secret env. DB_PASSWORD is an app secret and is injected automatically —
# do NOT put it here.
#
# DB_URL and DB_USER are READ FROM fly.toml rather than restated (MCO-334). They
# used to be hardcoded here, and had drifted to `ep-icy-wood-a2vogqwy-pooler`,
# an endpoint that no longer exists — so `--once` was pointed at a dead host
# while the web app ran against `ep-withered-truth-a2d65fv7-pooler`. A smoke test
# against the wrong database is worse than no smoke test.
FLY_TOML="$(dirname "$0")/../fly.toml"
if [[ ! -f "$FLY_TOML" ]]; then
  echo "Error: cannot find fly.toml at $FLY_TOML" >&2
  exit 1
fi

# Pull `KEY = 'value'` out of fly.toml's [env] block. Deliberately strict: an
# empty result is a hard error, so a renamed key fails loudly here instead of
# silently sending the machine at AppConfig's localhost default.
read_fly_env() {
  local key="$1"
  local value
  value="$(sed -n "s/^[[:space:]]*${key}[[:space:]]*=[[:space:]]*['\"]\(.*\)['\"][[:space:]]*$/\1/p" "$FLY_TOML" | head -1)"
  if [[ -z "$value" ]]; then
    echo "Error: $key not found in $FLY_TOML" >&2
    exit 1
  fi
  printf '%s' "$value"
}

DB_URL="$(read_fly_env DB_URL)"
DB_USER="$(read_fly_env DB_USER)"

# fly.toml names the web app's *pooled* endpoint. The ingestion holds session
# advisory lock 7331 for its whole run, and through the pooler a watchdog kill
# can return the session to the pool with the lock still held, stranding it
# (IngestServerFiles.kt). So both modes take the direct endpoint, as prod.yml's
# ingest-scheduler does (MCO-348). The direct host is the pooled one without
# `-pooler`; refuse to go on if that rule stops holding.
DB_URL="${DB_URL/-pooler./.}"
if [[ "$DB_URL" == *-pooler* ]]; then
  echo "Error: could not derive the direct endpoint from $DB_URL" >&2
  exit 1
fi

ENV_ARGS=(
  --env "DB_URL=$DB_URL"
  --env "DB_USER=$DB_USER"
  --env "ENV=PRODUCTION"
  --env "SKIP_MICROSOFT_SIGN_IN=true"
)

# FORCE_REINGEST passes through to the machine when set: `all`, `true` or a
# version list (documentation/configuration.md). It is how a full re-ingest is
# timed on the production machine without an ExtractionVersion bump:
#   FORCE_REINGEST=all ./webapp/scripts/ingest-machine.sh --once
# Refused for the scheduled machine, where it would re-ingest every night.
if [[ -n "${FORCE_REINGEST:-}" ]]; then
  ENV_ARGS+=(--env "FORCE_REINGEST=$FORCE_REINGEST")
fi

usage() {
  echo "Usage: $0 [--once]"
  echo ""
  echo "  --once   Run one immediate ingestion against prod and exit (smoke test)."
  echo "           Default (no flag) creates the recurring daily scheduled machine."
  echo ""
  echo "  FORCE_REINGEST=all|<versions> with --once re-ingests regardless of the ledger."
  exit 1
}

MODE="schedule"
case "${1:-}" in
  --once) MODE="once" ;;
  "")     MODE="schedule" ;;
  -h|--help) usage ;;
  *) echo "Unknown option: $1"; usage ;;
esac

if [[ "$MODE" == "schedule" && -n "${FORCE_REINGEST:-}" ]]; then
  echo "Error: FORCE_REINGEST is for --once only; on the daily machine it would re-ingest every night." >&2
  exit 1
fi

# Resolve the exact image the app is currently running so the CLI runs identical
# code to the deployed web process. Honors a manual `IMAGE=<ref>` override; else
# pins the deployed image by TAG from `fly image show --json`, which returns an
# ARRAY of {Registry, Repository, Tag, Digest} (the image lives on GHCR, e.g.
# ghcr.io/evengul/mc-org:sha-<commit>). We use the tag rather than the digest:
# `fly machine run` fails to launch from a cross-registry `@sha256:...` digest
# ref ("could not launch machine") but launches fine from the tag.
if [[ -n "${IMAGE:-}" ]]; then
  echo "Using image from \$IMAGE override: $IMAGE"
else
  echo "Resolving current image for app '$APP'..."
  IMAGE="$(fly image show -a "$APP" --json 2>/dev/null \
    | jq -r 'first | .Registry + "/" + .Repository + ":" + .Tag')"
  if [[ -z "$IMAGE" || "$IMAGE" == *null* ]]; then
    echo "Could not auto-resolve the image. Run 'fly image show -a $APP', then re-run with:"
    echo "  IMAGE=<registry>/<repository>:<tag> $0 ${1:-}"
    exit 1
  fi
  echo "Using image: $IMAGE"
fi

if [[ "$MODE" == "once" ]]; then
  echo "Running a one-off ingestion (immediate, then destroyed)..."
  exec fly machine run "$IMAGE" \
    --app "$APP" \
    --region "$REGION" \
    --restart no \
    --rm \
    --vm-size performance-1x \
    --vm-memory 2048 \
    --entrypoint "$ENTRYPOINT_CMD" \
    "${ENV_ARGS[@]}"
else
  echo "Creating the DAILY scheduled ingestion machine..."
  exec fly machine run "$IMAGE" \
    --app "$APP" \
    --region "$REGION" \
    --schedule daily \
    --restart no \
    --vm-size performance-1x \
    --vm-memory 2048 \
    --entrypoint "$ENTRYPOINT_CMD" \
    "${ENV_ARGS[@]}"
fi
