# Logging policy

What Seam is allowed to put in a log line, and why. Written for MCO-339 (Epic B), before log
shipping was turned on — so this is a standard to hold to, not a description of a cleanup.

## The posture: pseudonymous

**Minecraft UUIDs and usernames are acceptable in logs. Nothing else that identifies a person is.**

A Minecraft username is a public in-game identity — visible to everyone on any server the player
joins — and it is the entire domain of this app. It is also the only practical handle for debugging
a sign-in problem someone reports. Trading it away buys little privacy and costs a lot of
debuggability.

Everything else is out: email addresses, request query strings, raw database driver messages, and
user-authored content (project names, idea text).

There is deliberately **no real email anywhere in the system** — see below.

## Rules

1. **Never log an exception whose message can carry data.** The rendered stack trace starts with
   `getMessage()`, so `logger.error("...", e)` leaks exactly as much as interpolating the message.
   Three known offenders, all handled:
   - kotlinx-serialization appends `"\nJSON input: " + input` to decoding failures
     (`exceptionsWithDebugInfo` defaults to true). See `ApiProvider.logDeserializationFailure`.
   - PostgreSQL appends `DETAIL: Key (column)=(value) already exists`. See
     `DatabaseSteps.logDatabaseFailure`, which keeps SQLState, constraint, table and routine and
     drops the message.
   - java-jwt's `JWTParser` throws `JWTDecodeException("The string '%s' doesn't have a valid JSON
     format.")` with the base64-decoded header or payload as `%s`. The auth cookie is that input,
     and anyone can send one. See `ConvertTokenStep`, which logs the exception's class only.
2. **Log `request.path()`, never `request.uri`.** `uri` includes the query string; `path()` does
   not. The same goes for a URL Seam calls out to: log its host and encoded path, never the URL
   itself. Ktor's `CallLogging.defaultFormat` used `path()`, but appended a redirect's `Location`
   header whole; `Monitoring.kt` has its own format since MCO-637.
3. **Never log a response body from an upstream API.** Status, URL and byte count only. A truncated
   body at DEBUG is acceptable, because DEBUG is off in production.
4. **Never log whole domain events or entities.** `SeamEvent` payloads carry project and idea names.
   Log the type plus opaque ids.
5. **No `println` / `System.out` / `System.err` outside `cli/`.** They bypass logback entirely, so
   no level policy, filter or appender can ever suppress them.
6. **Levels are a safety mechanism, not just noise control.** See `logback.xml`: root defaults to
   INFO via `${LOG_LEVEL:-INFO}`, and `app.mcorg` has its own `${APP_LOG_LEVEL:-INFO}` because
   `ValidationSteps` logs raw request parameter values at DEBUG. Neither goes below INFO in
   production.

7. **Secret-bearing types get a redacting `toString()`.** Any data class holding a token, a bearer
   or HMAC secret, or a verbatim upstream body overrides `toString()` using
   `app.mcorg.logging.redacted(...)`, which renders `<redacted:N>`. The generated `toString()` on a
   data class prints every field, so a type without an override is one `logger.debug("$thing")`
   from leaking. `RedactionTest` seeds a secret into each and asserts it does not survive.
8. **MDC keys are an allowlist.** `ALLOWED_MDC_KEYS` in `Monitoring.kt` is the set permitted to
   reach the encoder. Today's pattern renders only `%X{call-id}`, so anything else is silently
   dropped — but a JSON encoder emits the *entire* MDC map, so adding a key is a decision to
   publish it.
9. **Caller-supplied input never lands in a log field unvalidated.** `X-Request-Id` becomes the
   call id and is rendered on every line; `isAcceptableCallId` constrains it to a charset and 64
   characters, so a caller cannot forge a log line or blow up field cardinality.

## Site-by-site decisions

| Site | Contains | Decision |
| --- | --- | --- |
| `CreateUserIfNotExistsStep` | Minecraft UUID + username at every sign-in, old→new on rename | **Accepted.** Public in-game identity, and the primary debugging handle for sign-in. |
| `InProcessEventBus` | previously the whole `SeamEvent` | **Fixed.** Now handler name, event type, worldId, actorId. Payloads carry user-authored project and idea names. |
| `RolePlugins` (demo-user block) | username + full request URI | **Fixed.** Now `path()`. |
| `DatabaseSteps` (4 sites, all through `logDatabaseFailure`) | raw `SQLException` | **Fixed.** SQLState + constraint + table + routine; message withheld. Constraint and table are read from the first `PSQLException` in the cause chain, so a batch failure's `BatchUpdateException` wrapper keeps them too (MCO-422). Non-SQL exceptions keep their stack trace — that is code locations, not row data. |
| `ApiProvider` deserialization | previously `println(e.message)` with OAuth tokens | **Fixed** (MCO-336). Target type + URL only. |
| `ApiProvider` non-2xx | previously an unbounded upstream error body | **Fixed** (MCO-338). Status + URL + byte count; truncated body at DEBUG only. |
| `ErrorBoundary` (`defaultHandleError`) | previously nothing at all | **Added** (MCO-350). Failure type, method, `path()`, user id. No exception object is attached. Levelled so ordinary outcomes stay quiet: validation, redirects and a missing token are silent, an expired token and a missing row are INFO, a refused authorization is WARN. The failure is rendered by its `toString()`, and not every variant is a `data object`. `ConvertTokenError` redacts its claim values (an incorrect claim's value is read from the client's token) and `FileError` its filename (meant for an uploaded schematic name); `IllegalConfigurationError`'s reason and `ChecksumMismatch`'s hashes print in full, deliberately — both are ours to write (MCO-423, pinned by `RedactionTest`). A new variant with a free-text field needs the same decision. *(Until MCO-423 this caveat said the fields were unpopulated; `incorrectClaim` had been logging a claim value at INFO all along.)* |
| `StatusPages` boundary (`Routing.kt`) | every uncaught `Throwable` | **Fixed** (MCO-326 review). Previously Ktor's `logError(call, cause)`, which hands the throwable to slf4j — and the rendered trace starts with `getMessage()`, so both libraries in the section above leaked through it. Now an app-owned line: exception types, `httpMethod`, `path()`, call id, and a stack trace with messages stripped (`describeWithoutMessages`). Pinned by `StatusPagesIT`, which asserts against the captured **log line**, not just the rendered page — the page was always clean, which is why this went unnoticed. |
| `ConvertTokenStep` | previously any java-jwt failure it did not map, at ERROR with the exception | **Fixed** (MCO-719, MCO-596). A malformed cookie is an `invalidToken()` and logs nothing; an unmapped java-jwt failure logs its class at INFO; anything else logs at ERROR via `describeWithoutMessages`. No message from java-jwt reaches the log. Pinned by `AuthPluginIT`, which sends a cookie whose payload decodes to non-JSON text and asserts that text is absent from every captured line. |
| `CallLogging` (`Monitoring.kt`), the `inbound` line | one line per request: method, `path()`, route template, numeric status, `ms`, call id, `auth=`, `prefetch=1` | **Added** (MCO-637). Replaces Ktor's default format, which appended `-> <Location>` to every redirect, so each sign-in logged the Microsoft authorize URL with its `state` query parameter. No query string, header or body. `prefetch=1` is a verdict on `Sec-Purpose`/`Purpose`, never their text. `auth=` is `AuthPlugin`'s verdict on the session cookie (MCO-828): `none` (no cookie), `valid`, `expired`, `refused` (there but does not verify), or `-` (exempt path, or no route), never the cookie or a claim from it. Only `none` is redirected to `/auth/sign-in`; `expired` and `refused` go to `/auth/sign-out?error=…`. Pinned by `InboundCallLoggingTest`, which reads every logger and seeds a secret into a query, `Authorization`, a cookie, a body and a redirect target. |
| `OutboundCallLogging`, the `outbound` line | one line per attempt on all three `OutboundHttp` clients: client, method, host, path, status or `error=<exception class>`, `ms` (to response headers; the body is never read), `attempt`, `bytes` (`Content-Length`, else `-`), call id | **Added** (MCO-637). Ktor's `Logging` plugin is not used: it logs full URLs with query strings, and `Authorization` at HEADERS. The `webhook` client logs `delivery=<first id> batch=<n>` and **no path**, because a subscriber's callback URL can carry its token in the path (Discord's `/api/webhooks/{id}/{token}`). An exception's message is never logged (rule 1). `call=-` for calls no request caused (webhook delivery, the nightly ingest). Pinned by `OutboundCallLoggingTest`, which seeds a secret into a query, `Authorization`, the request and response bodies, an exception message and a webhook path. |
| `GetServerFileStep` timeout | version + the configured budgets | **Accepted** (MCO-346, reworded MCO-552). No exception message at all since the download moved onto the shared Ktor client: a mid-body stall arrives as a chain of `ClosedByteChannelException`s with the socket timeout at the root, and none of their messages says anything a fixed line does not. The generic branch still attaches the throwable for a non-timeout failure — a Mojang CDN URL and a Ktor stack, no user data. |

### The call id is user-visible

Since MCO-350 the 500 page and the generic error alert print this request's call id, so a user can
quote it in a report. That is safe *because* of the MCO-341 rules above: an inbound `X-Request-Id`
is only adopted if it matches `[A-Za-z0-9+/=_-]{1,64}`, and anything else is replaced by a
server-generated UUID. The id is opaque and says nothing about the user or the failure.

Keep it that way. If a call id ever becomes derived from something meaningful — a user id, a
session, a tenant — it stops being safe to render and this decision has to be revisited.

## On email

`users.email` existed but never held an email. Every row was created with the synthetic placeholder
`'<minecraft-uuid>@minecraft.temp'`, because the Microsoft/Xbox sign-in flow yields only a UUID and
a username and the column was `NOT NULL`. Verified against production before removal: 7 of 7 rows
were placeholders, 0 were real.

**Decision: do not collect one.** `V2_53_0__drop_users_email.sql` drops the column. Nothing consumed
it — there is no email notification path, and the only reader was an admin table column rendering
`<uuid>@minecraft.temp` to the screen. Collecting an address the product does not use would convert
a pseudonymous dataset into personal data and make every downstream question (retention, deletion,
export) harder, for no feature.

If a real use appears — account recovery, email notifications — fetch it then. `openid` is already
in the OAuth scope (`GetSignInPipeline`), so it is an `email` scope plus an `id_token` claim away.
Note that adding the scope changes the Microsoft consent screen every user sees, and that this
policy would then need a "never log the email address" line, which rule 1 already implies.

Side effects removed with the column: the admin user table no longer shows a placeholder column, and
`actorDisplayName()` no longer attributes events to `<uuid>@minecraft.temp` for a bare `Profile`
actor — it returns `null`, which `actorName` already permits.

## Where the logs go

The app writes plain text to stdout (`logback.xml`, no JSON encoder). A separate Fly app,
`mcorg-log-shipper` (`webapp/log-shipper/`), reads the `mcorg` app's lines from Fly's NATS log
stream and sends them to the Axiom dataset **`mcorg`**, in the Axiom org `mcorg`, EU edge
(`eu-central-1`). The nightly ingest machine runs inside the `mcorg` app, so its lines arrive too.
Set up in MCO-343.

Each event is Fly's envelope: the log line itself in `message`, plus `fly.app.name`,
`fly.app.instance`, `fly.app.process_group`, `fly.region`, `host`, `log.level` and `timestamp`,
which the shipper copies into `_time`. `log.level` is Fly's, not logback's: Fly derives it from the
stream, and logback writes every level to stdout, so filter on `message` for the real level. A starter query:

```
['mcorg'] | where message has_cs "ERROR" | project _time, message
```

The `inbound` and `outbound` lines (MCO-637) are `key=value` pairs, so `parse-kv` splits them.
Where a sign-in's time went, by upstream host:

```
['mcorg']
| where message has_cs "outbound client=api"
| parse-kv message as (host:string, path:string, status:string, ms:long, attempt:long, call:string) with (pair_delimiter=" ", kv_delimiter="=")
| summarize avg(ms), max(ms), count() by host, path
```

Group by `call` instead to read one sign-in's calls in order.

The shipper is deployed by hand, from its own directory (`cd webapp/log-shipper && flyctl deploy`;
from the repository root the build context is the root and the Dockerfile's `COPY vector.toml`
fails). Its secrets are listed in `fly.toml` there. Two choices in it were measured, not assumed (2026-12-07):

- **Vector stays at 0.29.1**, the version `flyio/log-shipper` ships. From 0.33 Vector's NATS source
  uses the `async_nats` client, and Fly's log stream answers it with `authorization violation` for
  the same org and token 0.29.1 connects with (0.63 tried; subject and sink ruled out).
- **An `http` sink, not the `axiom` sink.** The org is in Axiom's EU edge, and the `axiom` sink
  only gained `region` in late 2025, long after that client change. The `http` sink posts NDJSON
  to `https://eu-central-1.aws.edge.axiom.co/v1/ingest/mcorg` with the token as a bearer.

A line written by the app was queryable in Axiom about one second later.

The shipper buffers in memory only. If Axiom stays unreachable past the sink's retries, or the
shipper restarts mid-outage, those lines are lost to Axiom, though Fly still has the most recent
ones. Accepted at this traffic level; a disk buffer would need a volume, which is not worth it yet.

Both tokens it holds were created with a one-year expiry (2027-12-07, set on 2026-12-07). Rotate
them before then: create the new token, `flyctl secrets set` it, and revoke the old one.

When Axiom is unreachable or its MCP token has expired, `flyctl logs -a mcorg --no-tail` still
reads the last lines from Fly directly. It stays a CLI on purpose: the Fly connector has no logs
tool, and the fallback must not depend on Axiom. [connectors.md](connectors.md) covers querying
the dataset through the Axiom connector, including which field holds the app's own log level.

### The CPU quota series

The shipper also copies three of Fly's metrics into the same dataset, once a minute, from Fly's
Prometheus `federate` endpoint (MCO-654): `fly_instance_cpu_balance`, `fly_instance_cpu_baseline`
and `fly_instance_cpu_throttle` for every machine in the `mcorg` app. Fly has no alerting on its
own metrics and keeps them for about 15 days, so this is what makes throttling alertable and its
history outlive that. Each sample is one event with `source` = `fly-metrics`, `metric`, `value`,
`fly.app.name`, `fly.app.instance` and `fly.region`, and no `message`. Queries over log lines
filter on `message`, so they never see them.

```
['mcorg']
| where source == "fly-metrics" and metric == "fly_instance_cpu_balance"
| summarize min(value) by bin(_time, 5m), ['fly.app.instance']
```

What the numbers mean, measured on 2026-12-08 against the arn and fra machines:

- **`balance` is in units of 10 ms.** An idle `shared-cpu-1x` gains about 6 per second (its
  6.25% baseline, less the 0.2–0.4% it uses) and tops out at 50,000, which is Fly's documented
  500 s. A deploy restarts the machine at about 5,000 (50 s, not the 5 s Fly's docs say), and the
  JVM's boot spends about 10 s of that. It takes about two hours to refill.
- **`baseline` is the fraction of a core**: 0.0625 for a shared vCPU, 1.0 for `performance`
  (the `ingest-scheduler` machine). A `performance` machine reports a balance of about 80,000
  that means nothing, since it is never throttled.
- **`throttle` is a counter of time spent throttled.** It resets when the machine restarts. In the
  11 days Fly still held on 2026-12-08 it never left 0.
- **A `balance` sample sometimes reads exactly 0 for a single scrape**, between ordinary readings
  and with no throttling: 2026-12-07 at 23:05:30 and 23:30:00 on a balance near 20,000, and
  2026-12-03 at 11:00 during a restart. Leave exact zeros out of any balance alert. Real
  depletion shows up in `throttle`.
- **`federate` returns each series' latest sample, however old.** A stopped machine keeps
  reporting the sample it last had, with that sample's time, so the same event can arrive more
  than once. Group by `_time` and instance when counting.

## Alerts

Axiom monitors on the `mcorg` dataset are the only alerting Seam has. Fly's health check on
`/test/ping` routes traffic and restarts machines, and tells nobody. Every monitor sends to one
email notifier, **Seam alerts**, at `alerts@seam.gg`, which a Cloudflare Email Routing rule on
`seam.gg` forwards to the owner. Set up in MCO-344.

| Monitor | Type | Fires when |
|---------|------|------------|
| Ingest: no success line in 26 h | Threshold, every 30 min over 1560 min, below 1 | `Server-files ingestion completed successfully` has not been logged for 26 h |
| Ingest: run failed or lock stuck | Match event | a line has `Server-files ingestion failed`, `Unexpected error during server-files ingestion` or `looks stuck` |
| Ingest: advisory lock lost, or ingestion went through the pooler | Match event | a line has `was not held at release time`, `changed backend mid-run` or `Failed to release ingestion advisory lock`, or a HikariCP pool init with `(pooled)` comes from a machine whose `fly.app.process_group` is not `app` (MCO-348) |
| Ingest: version has items with no Seam glyph | Match event, low priority | an `unmappedItemCount=N` summary line has N > 0 (MCO-713) |
| Webhooks: delivery poller cannot reach the outbox | Threshold, every 5 min over 30 min, at or above 4 | the webhook poll loop failed to claim, or threw, 4 or more times (MCO-793) |
| Webhooks: subscription auto-deactivated | Match event | a subscription switched itself off after 10 failed deliveries in a row (MCO-793) |
| CPU: web machine throttled | Threshold, every 5 min over 10 min, above 0, per instance | `fly_instance_cpu_throttle` rose: the machine was held to its baseline because its burst balance ran out (MCO-654) |
| CPU: burst balance under 10 s | Threshold, every 5 min over 5 min, below 1,000, per instance | the lowest non-zero `fly_instance_cpu_balance` sample is under 10 s. A deploy restarts at about 50 s and boot spends about 10 s of that, so this stays quiet through deploys. `performance` machines report about 80,000 and never cross it (MCO-654) |

The first ingest monitor is the one that matters. It catches every way the nightly ingest can go wrong,
including the ones nothing logs: a run that never fired, a process that hung past the watchdog, or a
shipper that stopped delivering (an expired token, a crashed `mcorg-log-shipper`). So when it fires,
first check whether *any* `mcorg` lines are reaching Axiom. Then read the `ingest-scheduler`
machine's exit code: the Fly connector's `list_machine_events` for app `mcorg`, or
`flyctl machine status <ingest-scheduler id> -a mcorg` (see [connectors.md](connectors.md)).
Then check the `minecraft_version_ingestion` ledger for the version marked `FAILED`. The second ingest monitor reports the
same failures as soon as the line is written, and the stuck-lock line names the
`pg_terminate_backend` call that recovers it. The ingest exits 0 when the version list has nothing
new, and it still logs the success line, so a quiet night does not fire it.

The two webhook monitors, their thresholds and what to do when they fire are in
`documentation/webhook-contract.md`, "Operating the outbox".

The two CPU monitors read the series described under "The CPU quota series". When either fires,
the machine is spending more CPU than a shared vCPU's 6.25% baseline allows. That is either sustained
traffic or a hot loop. `fly_instance_cpu{mode="user"}` in Fly's Prometheus shows which one, and
MCO-654 has the sizes and prices to scale to.

Three facts about these lines, measured on 2026-12-07:

- **The ingest machine has no process group.** Its `fly.app.process_group` is empty, while the web
  machine's is `app`. Filter on `message`, never on the process group, or the monitor sees nothing.
  The one safe use is excluding the web machine: `!= "app"` does match the empty value (the pooler
  monitor relies on it, checked 2026-12-08 against three days of pool-init lines).
- **Every deploy runs an ingest.** `prod.yml` recreates `ingest-scheduler`, a new machine starts at
  once, and Fly's `daily` schedule then counts from that moment. So the run time drifts with
  deploys. The 26 h window does not depend on it.
- **An empty window counts as 0.** On an events dataset, `count()` over no matches is 0 rather than
  "no data", so "below 1" fires without `alertOnNoData`. A test monitor proved this, and proved
  delivery, before it was deleted.

A monitor created before its first matching line exists, or whose first run is aligned to a time
before that line, fires once on creation and resolves on the next run.

## Retention

**30 days**, set on the Axiom dataset when it was created (MCO-343). With usernames and UUIDs in
the stream the dataset is pseudonymous personal data, so the window is bounded. The privacy page
states the same number (`LOG_RETENTION_DAYS` in `PrivacyPage.kt`); change the dataset and the
constant together.
