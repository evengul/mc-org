#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(dirname "$0")"
WEBAPP_DIR="$SCRIPT_DIR/.."

usage() {
    echo "Usage: $0 [--database] [--integration] [--exclude-unit-tests] [-- <maven-args>...]"
    echo ""
    echo "Runs unit tests by default (no Docker required)."
    echo ""
    echo "Options:"
    echo "  --database            Include database tests (requires Docker)"
    echo "  --integration         Include integration tests (requires Docker and the app running)"
    echo "  --exclude-unit-tests  Skip unit tests"
    echo ""
    echo "Anything after a literal '--' is forwarded verbatim to the underlying 'mvn test' runs,"
    echo "e.g. narrow to one class:  $0 --database -- -Dtest=IngestionLedgerStepsTest"
    exit 1
}

DATABASE=false
INTEGRATION=false
UNIT=true
PASSTHROUGH=()

while [[ $# -gt 0 ]]; do
    case "$1" in
        --database)
            DATABASE=true
            shift
            ;;
        --integration)
            INTEGRATION=true
            shift
            ;;
        --exclude-unit-tests)
            UNIT=false
            shift
            ;;
        -h|--help)
            usage
            ;;
        --)
            shift
            PASSTHROUGH=("$@")
            break
            ;;
        *)
            echo "Unknown option: $1"
            usage
            ;;
    esac
done

# A worktree builds against its own Maven repository so a sibling worktree's
# `install` cannot replace the app.mcorg jars underneath this one. The hook sets
# this up on EnterWorktree; a hand-made worktree (`claude -w`, `git worktree
# add`) has no hook, so provision it here rather than silently sharing ~/.m2.
if [[ ! -f "$WEBAPP_DIR/.mvn/maven.config" ]]; then
    bash "$SCRIPT_DIR/worktree-m2.sh" "$WEBAPP_DIR" >/dev/null 2>&1 || true
fi

# In a cloud session, the hook's background build must finish first: two Maven runs in one
# checkout write the same target/ directories (MCO-658).
. "$SCRIPT_DIR/lib/build.sh"
seam_wait_for_cloud_setup

cd "$WEBAPP_DIR"

if [[ ! -f mc-web/src/main/resources/keys/private_key.pem ]]; then
    echo "Generating JWT signing keys..."
    (cd mc-web && bash create-keys.sh)
fi

# One Maven run per invocation where possible. With Kotlin incremental compilation off (MCO-378)
# every `mvn test` recompiles all six modules from scratch (~45s), so the old separate
# `test-compile` pass, and a second `mvn test` for the database tier, each paid it again.
TEST_RAN=false
if [[ "$UNIT" == true && "$DATABASE" == true ]]; then
    echo "Running unit and database tests..."
    # mc-web's `database-tests` surefire execution runs the tagged tier after the unit tier,
    # in its own forks, in the same build.
    # -am: a passthrough `-pl mc-web` must still build the siblings from source (MCO-285).
    mvn test -am -B -Dseam.test.database.skip=false ${PASSTHROUGH[@]+"${PASSTHROUGH[@]}"}
    TEST_RAN=true
elif [[ "$UNIT" == true ]]; then
    echo "Running unit tests..."
    mvn test -B ${PASSTHROUGH[@]+"${PASSTHROUGH[@]}"}
    TEST_RAN=true
elif [[ "$DATABASE" == true ]]; then
    echo "Running database tests..."
    mvn test -pl mc-web -am -Dsurefire.excludedGroups= -Dgroups=database -B ${PASSTHROUGH[@]+"${PASSTHROUGH[@]}"}
    TEST_RAN=true
fi

if [[ "$INTEGRATION" == true ]]; then
    echo "Running integration tests..."
    # The failsafe goals run outside the lifecycle and compile nothing; compile here unless a
    # test run above already compiled the whole reactor (passthrough args may have narrowed it).
    COMPILE=()
    [[ "$TEST_RAN" == true && ${#PASSTHROUGH[@]} -eq 0 ]] || COMPILE=(test-compile)
    mvn ${COMPILE[@]+"${COMPILE[@]}"} failsafe:integration-test failsafe:verify -pl mc-web -am -B ${PASSTHROUGH[@]+"${PASSTHROUGH[@]}"}
fi
