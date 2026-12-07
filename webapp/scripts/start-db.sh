#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

docker compose -f docker-compose-local.yaml up -d
echo "Database started on localhost:5432, file storage (Garage) on localhost:3900"
