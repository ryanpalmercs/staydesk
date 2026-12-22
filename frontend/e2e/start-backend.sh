#!/usr/bin/env bash
# Starts the backend for the smoke tests: brings up the local docker Postgres if it isn't running
# (without wiping it), waits for it, then runs the backend with the local profile. Flyway applies
# any new migrations on startup. The setup step clears test data before each run.
set -euo pipefail
cd "$(dirname "$0")/../.."

docker compose up -d postgres-local >/dev/null

for _ in $(seq 1 30); do
    if docker exec staydesk_dev pg_isready -U postgres -d staydesk_dev >/dev/null 2>&1; then
        break
    fi
    sleep 1
done

cd backend
SPRING_PROFILES_ACTIVE=local exec ./gradlew bootRun --quiet
