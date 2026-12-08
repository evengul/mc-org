# Seam webhook wire contract

**mc-org is the producer, and this file is canonical.** The contract previously lived only in the
*consumer* (`seam-discord/CLAUDE.md`), which is backwards — and it matters now that
`seam-server-dashboard/plans/discord-player-notifications.md` describes a second producer cloning
the same shape.

If this document and any code disagree, the code wins and this document is a bug. The pieces it
describes live in `mc-web/src/main/kotlin/app/mcorg/webhook/` and
`mc-web/src/main/kotlin/app/mcorg/event/EventEnvelope.kt`.

## Delivery

A delivery is an HTTP `POST` from the Seam poller to a subscription's `callback_url`, carrying one
or more event envelopes as JSON.

| | |
| --- | --- |
| Method | `POST` |
| Content-Type | `application/json` |
| Signature header | `X-Seam-Signature: sha256=<lowercase hex>` |
| Delivery ids header | `X-Seam-Delivery-Ids: <comma-separated outbox row ids>` |
| User-Agent | `Seam (+https://app.seam.gg)` — informational, do not gate on it (was Ktor's default `Ktor client` before 2026-09-08) |
| Request timeout | 5s |
| Attempts | 3 — immediate, then +30s, then +5min |
| Auto-deactivation | after 10 consecutive failures for a subscription; events still queued for it are dropped, never replayed |

### Callback URL

Producer-controlled and stored per subscription. For Discord it is built by
`buildDiscordCallbackUrl`:

```
<SEAM_DISCORD_URL>/seam-events/<channelId>[?compact=1]
```

The query string is **not** covered by the signature (which is over the body alone). That is
acceptable because nothing is acted on without a validly signed body — but it does mean a
callback URL must never carry anything security-relevant.

Callback URLs are SSRF-checked before a subscription is stored (`WebhookCallbackUrl.isSafe`), and
must be HTTPS in production.

### Outside production

Only production delivers to every subscription. Every other database (a worktree's Neon branch, a
PR preview's) is a fork of production. It carries production's subscriptions, with their callback
URLs and secrets, and whatever production's outbox still held as `PENDING` when the fork was made.
So outside `ENV=PRODUCTION` the poller delivers a batch only when its subscription's
`callback_url` is under the configured `SEAM_DISCORD_URL` **and** its `secret` is the configured
`SEAM_WEBHOOK_SHARED_SECRET`, which means a subscription that app could have created itself
(`WebhookDeliveryScope`). With either variable unset, which is the default for worktrees and
previews, it delivers nothing.

A refused batch makes no request. Its rows go straight to `FAILED`, and nothing is counted against
the subscription, which stays active. The refusal itself spends no attempt; a row copied while
`IN_FLIGHT` has already had one charged by the claim that reclaimed it.

The guard has one hole, and it is the configuration `configuration.md` already forbids:
production's Worker URL **and** production's secret on a non-production app. seam-discord checks
every delivery against a single `SEAM_WEBHOOK_SECRET`, so that is also the only configuration in
which a fork's own posts reach Discord, and in it a copied subscription looks exactly like one the
fork created. Closing it would take a marker on each subscription saying which environment
created it.
*(Until 2026-10-07 a fork delivered along the copied subscriptions, which posted test events and
duplicates of production's pending events to production's Discord channels — MCO-592.)*

### Signature

`X-Seam-Signature: sha256=<hex>` where `<hex>` is the lowercase hex HMAC-SHA256 of the **exact raw
request body**, keyed by the subscription's `secret`.

> **Verify over the raw received bytes.** Seam stores payloads as JSONB and round-trips them, so
> the signed body is the database-normalised JSON. Parsing and re-serialising before verifying
> will produce a different byte sequence and fail. This is the single most likely way to get a
> receiver wrong.

Compare in constant time. On failure return `401` and do nothing else.

### Delivery ids

`X-Seam-Delivery-Ids` carries the outbox row ids in this POST, comma-separated. They are stable
across retries of the same row, so a receiver can suppress a repeat.

This exists because the producer retries on a 5s timeout: a receiver that returns 2xx just after
that timeout fires has already acted on a delivery Seam is about to send again. Without a key,
that is a duplicate message with no way to detect it.

Plural because one POST may carry a batch — dedup per id rather than per request.

The header is **not** covered by the signature. It defends against Seam's own retries, not against
an attacker; an attacker who could forge it could equally forge the body, which the signature does
cover.

## Body

Two shapes, and a receiver must handle both:

- **One event** in the poll window → the bare envelope.
- **Two or more** → wrapped: `{ "events": [envelope, envelope, …] }`.

There is no `batch` flag. Normalise with something equivalent to:

```js
const envelopes = Array.isArray(payload.events) ? payload.events : [payload]
```

### Envelope

```json
{
  "event_type": "project_created",
  "world_id": 1,
  "timestamp": "2026-08-16T17:56:28Z",
  "actor": 42,
  "actor_name": "even",
  "data": { }
}
```

| Field | Type | Notes |
| --- | --- | --- |
| `event_type` | string | See the table below. |
| `world_id` | int | The world the event belongs to. |
| `timestamp` | string | ISO-8601 instant, UTC. |
| `actor` | int \| null | User id, or `null` for a system-originated action. |
| `actor_name` | string \| null | Display name. `null` when the actor is a system action *or* when the name is simply not populated — do not infer "system" from this field, use `actor`. |
| `data` | object | Event-specific; shape varies by `event_type`. |

`actor_name` is real and has been sent since MCO-228, but `seam-discord/CLAUDE.md` omits it from
its envelope list. Consumers should treat unknown fields as ignorable regardless.

## Event types

Eleven types are emitted (`SeamEvent.kt`). The six marked ✅ are the ones `seam-discord` currently
renders; see [Subscription filters](#subscription-filters).

| `event_type` | Rendered by seam-discord |
| --- | --- |
| `project_created` | ✅ |
| `project_status_changed` | ✅ |
| `project_resources_complete` | ✅ |
| `project_unblocked` | ✅ |
| `resource_milestone_reached` | ✅ |
| `resource_count_updated` | — |
| `task_toggled` | — |
| `production_path_generated` | — |
| `dependency_edge_added` | — |
| `dependency_edge_removed` | — |
| `idea_imported` | ✅ (as a new project, MCO-701) |

### `project_status_changed` keeps the old state words

`data.previous_state` and `data.new_state` use the vocabulary the event had before MCO-579 merged
states: Seam's `OPEN` goes out as `ACTIVE` and `SHELVED` as `ARCHIVED`. `PAUSED`, `DONE` and
`DECOMMISSIONED` go out as they are. `PENDING` and `CANCELLED` are no longer sent. A consumer
cannot tell planned from building on the wire, and renaming the words is a decision for the
consumers, not a side effect of the model (`wireName()` in `SeamEvent.kt`).

### A project is announced once, by the door that made it

Every way of creating a project announces it with exactly one event. A blank project, a recorded
farm and a schematic import publish `project_created`. **Importing a design (an idea, on the wire)
publishes `idea_imported` alone, and never `project_created` as well** (MCO-701, decided
2026-11-29). One action is one event, so a subscriber that counts both types does not see an
import twice; the cost is that a consumer which wants every new project must treat `idea_imported`
as one, which `seam-discord` does.

`idea_imported`'s `data` therefore carries what `project_created`'s does, under the same keys,
plus where the project came from:

```json
{ "idea_id": 7, "project_id": 42, "name": "Iron Farm", "already_built": false }
```

| Key | Type | Notes |
| --- | --- | --- |
| `idea_id` | int | The design the project was made from. |
| `project_id` | int | The project the import created. Same meaning as in `project_created`. |
| `name` | string | The **project's** name, which the review screen lets the importer change, so it can differ from the design's. Same key as `project_created`. |
| `already_built` | bool | `true` when the import recorded a build already standing in the world: the project is created `DONE`, not as work to do. |

`project_id`, `type` and `already_built` were added in MCO-701. An `idea_imported` row queued
before that carries only `idea_id` and `name`, so a consumer must still render without them.

**Neither event carries `type` since MCO-702** (2026-12-04): a project no longer has one.
`project_created`'s `data` is `{ "project_id", "name" }`. A row queued before the change may still
carry `type`; a consumer ignores it like any unknown key. *(Both events carried the project's
`ProjectType` name under `type` until then, and seam-discord appended it to the embed as
"📋 New project · Farming".)*

## Responding

Return **2xx quickly** once you have accepted the delivery — do the slow work afterwards (in a
Cloudflare Worker, `ctx.waitUntil`). The poller marks the row `DELIVERED` on any 2xx.

Anything else — non-2xx, a connection error, or exceeding the 5s timeout — counts as a failure:

1. The row's attempt count increments and it is rescheduled: +30s, then +5min.
2. After 3 attempts the row is marked `FAILED` and is not delivered again.
3. Independently, 10 **consecutive** failures deactivate the subscription entirely, and the events
   still queued for it are dropped. Turning it back on does not send them (MCO-797).

That last one is the sharp edge: **a receiver that 500s on every event will be silently switched
off upstream**, and reconnecting is a manual step. Returning 2xx for an event you do not care
about is correct behaviour; returning an error is not.

### Claiming, and why you may see a delivery twice

A row is not simply read and posted. The poller **claims** it first — one atomic
`UPDATE ... FOR UPDATE SKIP LOCKED` moves it to `IN_FLIGHT` and stamps `claimed_at` — so two
pollers scanning concurrently take disjoint sets rather than both delivering the same row.

A claim is a **lease, not a lock**: it is honoured for 5 minutes, after which another poller may
take the row back on the assumption that whoever held it died mid-delivery. That reclaim is what
stops a webhook being lost when a machine is killed between claiming and posting, and it is also
the one path that can produce a **duplicate delivery** — if the original poller had in fact already
posted successfully and merely failed to record it, the receiver sees the same event twice.

Two bounds keep that from running away, both added after review of MCO-357:

- a reclaim **spends an attempt**, so a row that strands repeatedly exhausts the same 3-attempt
  budget as one that fails outright, rather than being redelivered every 5 minutes forever;
- an outcome write is **fenced** on the row still being `IN_FLIGHT`, so a poller whose lease lapsed
  cannot overwrite the result recorded by the poller that superseded it.

**What this means for you:** deliveries are at-least-once, not exactly-once. Duplicates are rare
but possible, and `X-Seam-Delivery-Ids` is how you recognise one — see [Headers](#headers). A
receiver that cannot dedup should at minimum be idempotent per delivery id.

## Subscription filters

A subscription stores an `event_filter` array. `["*"]` matches everything; otherwise the filter is
an explicit list of `event_type` values (`eventMatchesFilter`).

**Decision (MCO-358): new Discord subscriptions are created with the rendered types, not
`["*"]`.**

The reasoning is bandwidth and nothing more: every delivery is an outbox row, an HMAC, and a POST
with a 5s timeout, and under `["*"]` the chattiest events in the system
(`resource_count_updated`, `task_toggled`) were the ones the Worker discarded anyway.

This paragraph used to make a stronger claim — that a failure on an unrendered event spends the
10-consecutive-failure deactivation budget just like a failure on one that matters — and that
claim was wrong in both directions. `seam-discord` returns 202 unconditionally once the signature
verifies, and its renderer simply returns nothing for a type it does not handle, so an unrendered
event never causes a failure *by virtue of being unrendered*; failures come from transport or
Worker faults, which do not care about the event type. And because any 2xx resets
`consecutive_failures` to zero, those chatty unrendered deliveries were in practice *protecting*
the subscription. Narrowing the filter removes those resets along with the (nonexistent) risk, so
the net effect on auto-deactivation is ambiguous and unmeasured. The decision stands on its actual
merit; the mechanism it was justified with does not exist.

The cost of this decision is a coupling that must be maintained by hand: when `seam-discord` learns
to render a new type, `DISCORD_RENDERED_EVENTS` in `DiscordSettingsPipeline.kt` has to be widened,
**and existing subscriptions must be updated** — a stored filter is not retroactively changed.
Other consumers are unaffected and may still subscribe with `["*"]`.

`idea_imported` was the first type added after that decision (MCO-701). Rather than ask every
connected world to reconnect, `V2_83_0` appended it to the stored filter of every Discord
subscription whose explicit list already holds `project_created`: an import is a new project, so
a channel that asked for new projects gets these too, and a hand-narrowed filter that left
`project_created` out is left alone. A future widening can do the same.

Reconnecting is safe: a world has at most one **active** subscription per Discord channel (a
partial unique index on `(world_id, metadata->>'discord_channel_id')`), and connecting a channel
that already has one updates it in place, filter, compact flag and all, rather than adding a
second (MCO-424). A deactivated subscription does not count, so a channel that was switched off
can be connected again.

*(Until MCO-424 this said "disconnect before reconnecting": connecting was a plain `INSERT`, so
reconnecting to pick up a new filter left two active subscriptions on the channel and every
rendered event was posted twice.)*

## Versioning

**Decision (MCO-358): no `version` field. Additive changes only, and a breaking change gets a new
callback path.**

`EventEnvelope.kt` used to say "envelope versioning is deferred until the first schema change",
which is a decision not to decide. The resolution:

- **Additive is always allowed.** New envelope fields, new `data` keys, new `event_type` values.
  Consumers must ignore unknown fields and unknown event types — every current consumer already
  does, and a receiver that does not is broken regardless of what this document says.
- **A `data` key may be removed once every consumer already renders without it** — that is, the
  consumer's code treats the key as optional and has a test for its absence. The removal is then
  invisible on the wire's receiving side, so it needs no new path. Name the consumers checked in the
  change and record it here. *(Added for MCO-702, the first use: `type` left `project_created` and
  `idea_imported` after seam-discord's renderer already fell back to "📋 New project" without it.)*
- **Anything else is breaking**, and a breaking change ships on a new callback path (`/v2/…`)
  rather than by mutating what existing subscriptions receive. This is available to us precisely
  because the callback URL is producer-controlled and stored per subscription, so old and new can
  run side by side and subscriptions migrate individually.

A `version` field was considered and rejected. It costs nothing to add, but it also does nothing
until a consumer branches on it, and a field that is present-but-unread is a false signal of
compatibility-handling that does not exist. Path-based versioning cannot be ignored by accident.

If a future consumer genuinely needs to negotiate, add the field then — it is an additive change,
which this policy permits.

## Operating the outbox (producer side)

Notes for whoever changes or deploys mc-org's end of this. A receiver can skip this section.

**Rolling back.** An older image cannot be started against a newer schema: `SchemaValidation`
refuses to boot when an applied migration is missing from the build (MCO-551). So a Fly image
rollback past V2_59 does not happen, and with it the case MCO-433 was filed for, where a pre-MCO-357
build scanning only `PENDING` would never see the rows left `IN_FLIGHT`. The case that remains
is a *forward* deploy of code that stops claiming, such as a revert of the claim logic that keeps
the migrations. Before shipping that, return any claimed rows to the queue:

```sql
UPDATE webhook_deliveries SET status = 'PENDING', claimed_at = NULL WHERE status = 'IN_FLIGHT';
```

Run it after the claiming build has stopped and before the new one starts, or rows stranded at
`IN_FLIGHT` are never delivered and never pruned. `pruneOldDeliveries` sweeps only `DELIVERED` and
`FAILED`.

**When the database fails.** The poll loop backs off and never spins (MCO-427). A cycle whose claim
or wake lookup failed waits 1s, then 2s, 4s and so on up to 5 minutes, with an ERROR line for each
query that failed (two per cycle while the database is down). A healthy cycle resets it. Delivery
resumes on its own once the database answers.

**Alerts (MCO-793).** Two Axiom monitors on the `mcorg` dataset send to the **Seam alerts** notifier
(`documentation/logging.md`, "Alerts"):

| Monitor | Type | Fires when |
|---------|------|------------|
| Webhooks: delivery poller cannot reach the outbox | Threshold, every 5 min over 30 min, at or above 4 | `Webhook DB op failed: claimDueDeliveries` and `Webhook poll cycle failed` lines, counted together |
| Webhooks: subscription auto-deactivated | Match event | `Webhook subscription <id> auto-deactivated after 10 consecutive failures` |

Why 4 in 30 minutes. A failed cycle waits at most 5 minutes, and a claim waits up to 30 s for a
connection (Hikari's `connectionTimeout`) before it fails. So a database that stays down writes at
least one claim line every 6 minutes, five per window, and an outage of any length keeps the alert
open. The first four lines arrive within seconds when connections are refused, and within about 5
minutes when they time out. A Neon cold start writes none, because it delays the claim instead of
failing it. One to three lines is a blip that recovered, and does not fire. Only the claim line is
counted, not `findNextScheduledDeliveryAt`, so that each failed cycle counts once. The alert
resolves once a 30-minute window holds fewer than four lines.

The deactivation line is written once, by the failure that switches the subscription off
(`WebhookStore.recordSubscriptionFailure`), with the subscription id and nothing else. Nothing in
the app turns a subscription back on. Reconnecting the Discord channel from world settings creates a
new subscription, because `UpsertDiscordSubscriptionStep` only matches an active one. To revive the
old one instead:

```sql
UPDATE webhook_subscriptions SET active = true, consecutive_failures = 0 WHERE id = <id>;
```

**Reviving it does not replay anything** (MCO-797). The statement that switches a subscription off
also fails every delivery still queued for it: each `PENDING` row, and each `IN_FLIGHT` row whose
claim has expired, becomes `FAILED` with `last_error = 'Subscription deactivated'`, and
`pruneOldDeliveries` deletes it 30 days later like any other failed row. A revived subscription starts
from an empty queue and receives only events published after it was switched back on. Events from
the time it was off are not delivered, so a receiver that needs them has to rebuild its state another
way. A delivery that was being sent at the moment of deactivation finishes normally. If that send
fails, the row goes back to `PENDING` and is sent on revival. Only the automatic switch-off clears
the queue. A subscription switched off by hand in SQL keeps its `PENDING` rows, and reviving it
sends them.

No alert watches for silence. An idle app delivers nothing, by design (autosuspend), so a missing
delivery line is not a fault.

**The status constraint.** V2_103 checks that exactly one CHECK on `webhook_deliveries` covers
`status`, and that it allows `IN_FLIGHT`. If a later migration changes the status set, drop the
constraint **by name** without `IF EXISTS`, so that a different name fails the migration instead
of leaving the old check in place.

**Changing the table under load.** Retention is 7 days for `DELIVERED` and 30 for `FAILED`, so the
table is small, and V2_59's single-transaction `ACCESS EXCLUSIVE` profile was fine. If it ever is
not, write a new CHECK as `ADD CONSTRAINT ... NOT VALID` followed by a separate
`VALIDATE CONSTRAINT`, and an index as `CREATE INDEX CONCURRENTLY` in a migration of its own (it
cannot run inside a transaction). The claim query was measured on 2026-12-07 with 200,000
delivered/failed rows and 23 due ones: a BitmapOr over the two `status`-leading indexes, 0.1 ms, no
sequential scan.

## Related

- `documentation/logging.md` — what may appear in a log line; delivery bodies and secrets may not.
- `seam-discord/CLAUDE.md` — the consumer. Should point here rather than restating the contract.
- MCO-357 — outbox claiming, the `IN_FLIGHT` status, and the delivery-ids header.
