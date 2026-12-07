#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

docker compose -f docker-compose-local.yaml up -d

# `up -d` succeeds as soon as the containers are created, even if Garage then dies on start
# (MCO-792: a kernel without IPv6 and a `[::]` bind exited 139 here, silently, until a test or
# an upload failed). Wait for the S3 API to answer: any HTTP status counts, an unsigned request
# gets 403. Then check it is still running, so a crash right after binding is caught too.
garage_up=false
for _ in $(seq 1 20); do
    code=$(curl -s -o /dev/null -w '%{http_code}' --max-time 2 http://localhost:3900 || true)
    if [[ "$code" != "000" ]]; then garage_up=true; break; fi
    [[ "$(docker inspect -f '{{.State.Running}}' mcorg-garage 2>/dev/null)" == "true" ]] || break
    sleep 1
done
if [[ "$garage_up" != true ]] \
    || [[ "$(docker inspect -f '{{.State.Running}}' mcorg-garage 2>/dev/null)" != "true" ]]; then
    echo "start-db: Garage (mcorg-garage) did not come up on localhost:3900 — $(docker inspect -f 'status {{.State.Status}}, exit code {{.State.ExitCode}}' mcorg-garage 2>/dev/null || echo 'no such container')" >&2
    # A panic ends in a long backtrace, so a plain tail shows only stack frames: print the
    # panic message and ERROR lines (colour codes stripped), and the tail only if there are none.
    garage_log=$(docker logs mcorg-garage 2>&1 | sed 's/\x1b\[[0-9;]*m//g' || true)
    errors=$(grep -A1 -E '^panicked at' <<<"$garage_log"; grep -E ' (ERROR|FATAL) ' <<<"$garage_log" || true)
    if [[ -n "${errors//[[:space:]]/}" ]]; then
        echo "start-db: Garage's log says:" >&2
        sed 's/^/  /' <<<"$errors" >&2
    else
        echo "start-db: last lines of Garage's log:" >&2
        tail -15 <<<"$garage_log" | sed 's/^/  /' >&2
    fi
    echo "start-db: full log: docker logs mcorg-garage" >&2
    exit 1
fi

echo "Database started on localhost:5432, file storage (Garage) on localhost:3900"
