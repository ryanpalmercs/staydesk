# Smoke tests

Playwright drives the real app in a browser against the local full stack:
- the docker Postgres
- the backend with the local profile
- the Vite dev server

Each run first clears the test data (reservations, folios, guests, rate overrides) and re-seeds rooms, so results don't depend on earlier runs.

## One-time setup

1. Docker Desktop running, and `psql` on your PATH.
2. A beta Supabase user whose `app_metadata.role` is `ADMIN`.
3. `frontend/.env.e2e.local` (gitignored):
   ```
   E2E_EMAIL=e2e@martinhousemotel.com
   E2E_PASSWORD=...
   ```
4. If the local database has never been set up: `cd backend && ./gradlew resetLocalDb`.

## Running

```
cd frontend
npm run e2e          # starts the backend and Vite if they aren't already running
npm run e2e:report   # opens the last run's report
```

## What's covered

- Sign in
- A walk-in booked tonight and checked in to a room (record-only terminal)
- Moving a checked-in guest to another room
- A phone booking for later: extended, a guest added, then cancelled

Manager-PIN approval isn't covered, because the Supabase admin key is a dummy in local config.
