# What a request costs

Since MCO-635 every request counts its own SQL statements and plan derivations, and times them.
This is the metric the "Request speed before launch" project works from: **statements per
request**. Production traffic is too thin for a p95. A statement count is exact, and time is
roughly statements × round trip, wherever the app and the database happen to be.

## Where to read it

**The log line, on every route.** The `inbound` line (`Monitoring.kt`) ends with four fields:

```
inbound method=PATCH path=/worlds/3/projects/44/plan/progress route=/worlds/{worldId}/projects/{projectId}/plan/progress status=200 ms=531 call=… auth=valid sql=21 db_ms=522 plans=1 derive_ms=2
```

| Field | Meaning |
| -- | -- |
| `sql` | Statements this request sent: one per query or update, one per batch chunk, one per transaction commit or rollback |
| `db_ms` | Time spent in those, including waiting for a pooled connection and Hikari's validation query |
| `plans` | Plan derivations (`GenerateGatheringPlanStep.derive`) |
| `derive_ms` | Engine time inside them: graph lookup or build, cost model, `GatheringPlanner.plan`. The derivation's own reads are in `db_ms`, not here |

In Axiom, `parse-kv` splits them like the other fields.

**`Server-Timing`, on the measured routes.** The `ServerTiming` route plugin sends the same numbers
plus `render` and `total`. It is installed on `/worlds`, the roadmap, and everything under
`/worlds/{worldId}/projects/{projectId}`. DevTools shows it under Network → Timing, and
`curl -D -` prints it:

```
Server-Timing: db;dur=726.7;desc="28 statements", derive;dur=3.5;desc="1 derivation", render;dur=30.4, total;dur=771.3
```

`render` is the time from the last database or engine work to the response: building the HTML and
any mapping after the last read. `total` stops when the response starts, so it leaves out transfer.
The header is opt-in per route, not app-wide, because the signed-out routes have no reader for
server internals.

## What is not counted

- **Hikari's `SELECT 1`.** A connection idle for more than 500 ms is validated on borrow, which is
  most clicks a person makes. That round trip happens below `DatabaseSteps` and is not in `sql`,
  though its time is in `db_ms`. Expect one per request, sometimes two.
- **Work the request starts but does not wait for.** The event bus and webhook delivery run in their
  own coroutine scopes, so their statements are not charged to the request that published the event.

## Measuring locally against a slow database

Statement counts don't depend on the database's distance, but timings do. A local database answers
in well under a millisecond, which hides exactly the cost the project is about. To put a round trip
back, run the app through `webapp/scripts/pg-latency-proxy.py`. The proxy adds a fixed delay to
everything the server sends, and it counts the round trips on the wire, which checks the app's own
count.

1. **A database to point at.** Copy the worktree's Neon branch into a throwaway container. That
   branch is already scrubbed down to the owner's data, about 100 MB. Use the direct endpoint, not
   the pooler, and match the server's major version:

   ```bash
   docker run -d --name latency-rig -e POSTGRES_PASSWORD=rig -p 5442:5432 postgres:18
   docker exec latency-rig pg_dump --no-owner --no-acl "<direct URL>" \
     | docker exec -i latency-rig psql -q -U postgres -d postgres
   ```

   Add `-c log_statement=all` to the `docker run` to read each request's statements back with
   `docker logs`. A batch insert is logged once per row there, but it travels as one round trip.

2. **The proxy.** `2.7` is production's round trip since the app moved to `fra` (MCO-636): the
   median of a pooled `SELECT 1`. On `/designs` the rig came within about 25% of production's
   server-side time, slightly optimistic, since Fly's shared CPU is slower than a dev machine. `22`
   reproduces the old `arn` numbers in MCO-635's audit.

   ```bash
   python3 -I webapp/scripts/pg-latency-proxy.py 5443 5442 2.7 /tmp/latency-rig.count
   ```

3. **The app,** pointed at the proxy with `sslmode=disable`, on one CPU like production. The values
   are `DB_URL=jdbc:postgresql://127.0.0.1:5443/postgres?sslmode=disable`, `DB_USER=postgres`,
   `DB_PASSWORD=rig` and the worktree's `PORT`, set on top of `local.env`'s other values.
   `run.sh` sources `local.env` itself, so start the app with `mvn exec:java -pl mc-web` (after a
   `mvn install`) under `MAVEN_OPTS=-XX:ActiveProcessorCount=1`.

4. **A request.** Sign in once with `curl -c jar http://localhost:<PORT>/auth/oidc/demo-redirect`,
   send `HX-Request: true` on fragment routes, and read `Server-Timing` or the log line. Request a
   route twice and report the second: the first pays the param and role cache misses.

The wire count from the proxy is the app's `sql` plus Hikari's validation, plus any event-bus work
that happened to run at the same time.

**A suspended database (MCO-820).** A fifth argument, `WAKE_MS`, makes the proxy stand in for
Neon's scale-to-zero: `kill -USR1 <proxy pid>` drops every open connection, and the next new one
waits `WAKE_MS` before it reaches PostgreSQL. `900` matches production's cold `db_ms`. Wait about
600 ms after the signal before the next request: Hikari skips validation for a connection used in
the last 500 ms, so a request straight after it borrows the dropped socket and fails with a 500
instead of paying the wake.

```bash
python3 -I webapp/scripts/pg-latency-proxy.py 5443 5432 2.7 /tmp/latency-rig.count 900
pkill -USR1 -f '^python3 -I webapp/scripts/pg-latency-proxy.py'
```

With it, a click after the signal takes about 1.1 s end to end and a warm one about 120 ms, which is
how the navigation progress bar was checked (it shows at 200 ms on the first and never on the
second).

*(The numbers from the first run are in MCO-635's audit document, 2026-12-08.)*
