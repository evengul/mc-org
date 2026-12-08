# Configuration reference

Every environment variable the webapp reads, where it is set, and what happens when it is missing.

**This table is the authoritative list.** The code side of it is a single file —
`webapp/mc-web/src/main/kotlin/app/mcorg/config/ConfigLoader.kt` — and `readConfig()` there is the
only place in `src/main` that calls `System.getenv`. If you add a variable, add it in both places.

Written for MCO-333, which found nine declaration sites and no list: `MODRINTH_URL` declared while
the code read `MODRINTH_BASE_URL`, `TEST_HOST` and `KTOR_LOG_LEVEL` declared but never read, and
several variables read but declared nowhere.

## How failures behave

Configuration is read once at startup and validated by `AppConfig.initOrExit()`, the first
statement of both `main()` entry points (the web app and the ingestion CLI). Three outcomes:

| Severity | When | Behaviour |
| --- | --- | --- |
| **Fatal everywhere** | `ENV` is set to something that does not parse | Log and `exit 1`, in every environment including LOCAL. The environment selects the security posture, so an unparseable value has no safe default (MCO-331). |
| **Fatal outside LOCAL** | A required variable is missing | Log and `exit 1` before Netty binds. |
| **Warning in LOCAL** | A required variable is missing | Log a warning and continue, so a fresh clone runs without a full env file. |

"Required" below means required in the environments named — the app exits at startup without it.

## Variables

Legend: **S** = secret (never in a committed file; Fly secret or GitHub secret).

| Variable | S | LOCAL | TEST | PRODUCTION | Default | Set in |
| --- | --- | --- | --- | --- | --- | --- |
| `ENV` | | optional | required | required | `LOCAL` when absent | `local.env`, `test.env`, `fly.toml`, `dev.fly.toml`, `ingest-machine.sh`, `prod.yml` |
| `PORT` | | optional | optional | optional | `8080` | `local.env` (per-worktree, allocated by `worktree-port.sh`) — unset everywhere else⁹ |
| `DB_URL` | | required | required | required | — | `local.env` (per-worktree), `test.env`, `fly.toml`, GitHub `production` var |
| `DB_USER` | | required | required | required | — | as `DB_URL` |
| `DB_PASSWORD` | S | required | required | required | — | `local.env`, `test.env`, Fly secret, GitHub secret |
| `SKIP_MICROSOFT_SIGN_IN` | | optional | optional | optional | `false` | `local.env`, `test.env`, `fly.toml`, `ingest-machine.sh` |
| `MICROSOFT_CLIENT_ID` | S | required¹ | required¹ | required¹ | — | `local.env`, Fly secret |
| `MICROSOFT_CLIENT_SECRET` | S | required¹ | required¹ | required¹ | — | `local.env`, Fly secret |
| `JWT_SECRET` | S | optional² | required | required | `LOCAL_JWT_SECRET` in LOCAL | Fly secret; `test.env`; `dev.yml` from GitHub secret `PREVIEW_JWT_SECRET` |
| `APP_HOST` | | unused³ | required | optional | `app.seam.gg` in PRODUCTION | `test.env`, `fly.toml` |
| `PREVIEW_PASSWORD` | S | unused | **required** | unused | — | `test.env`, `dev.yml` |
| `DEMO_USER` | | optional | **required⁷** | optional | none⁴ | `local.env.example`, `test.env`, `dev.fly.toml` |
| `WEBHOOK_ADMIN_SECRET` | S | optional | optional | optional⁵ | — | Fly secret (currently unset) |
| `EDGE_ORIGIN_SECRET` | S | optional¹¹ | optional¹¹ | **required** | — | Fly secret, and the Cloudflare Transform Rule that sends it |
| `SEAM_DISCORD_URL` | | optional | optional | optional | — | `fly.toml`; commented out in `local.env.example`¹⁰ |
| `SEAM_WEBHOOK_SHARED_SECRET` | S | optional | optional | optional⁶ | — | Fly secret; commented out in `local.env.example`¹⁰ |
| `MICROSOFT_LOGIN_BASE_URL` | | optional | optional | optional | `https://login.microsoftonline.com` | `fly.toml`, overridden per-test by WireMock |
| `XBOX_AUTH_BASE_URL` | | optional | optional | optional | `https://user.auth.xboxlive.com` | `fly.toml` |
| `XSTS_AUTH_BASE_URL` | | optional | optional | optional | `https://xsts.auth.xboxlive.com` | `fly.toml` |
| `MINECRAFT_BASE_URL` | | optional | optional | optional | `https://api.minecraftservices.com` | `fly.toml` |
| `LAUNCHER_META_BASE_URL` | | optional | optional | optional | `https://launchermeta.mojang.com` | nowhere — default is the intended value |
| `FORCE_REINGEST` | | optional | optional | optional | — | ad hoc, per ingestion run; in production, `FORCE_REINGEST=all ingest-machine.sh --once` (the script refuses it for the daily machine) |
| `INGEST_VERSIONS` | | optional | optional | optional | all supported versions | ad hoc: `latest` or a version list, for a fresh DB (cloud sessions); never in `fly.toml` |
| `FILE_STORAGE_ENDPOINT` | | optional¹² | required | required | local Garage `http://localhost:3900` | Fly secret; `test.env`; `dev.yml` from GitHub secret `PREVIEW_FILE_STORAGE_ENDPOINT` |
| `FILE_STORAGE_BUCKET` | | optional¹² | required | required | `seam-local` | Fly secret (`seam-files`); `test.env`; `dev.yml` (`seam-files-preview`) |
| `FILE_STORAGE_REGION` | | optional¹² | optional | optional | `garage` in LOCAL, `auto` (R2) elsewhere | `test.env` |
| `FILE_STORAGE_ACCESS_KEY_ID` | S | optional¹² | required | required | local Garage key | Fly secret; `test.env`; `dev.yml` from GitHub secret `PREVIEW_FILE_STORAGE_ACCESS_KEY_ID` |
| `FILE_STORAGE_SECRET_ACCESS_KEY` | S | optional¹² | required | required | local Garage key | Fly secret; `test.env`; `dev.yml` from GitHub secret `PREVIEW_FILE_STORAGE_SECRET_ACCESS_KEY` |
| `LOG_LEVEL` | | optional | optional | optional | `INFO` | nowhere — set ad hoc for a verbose local run⁸ |
| `APP_LOG_LEVEL` | | optional | optional | optional | `INFO` | nowhere — set ad hoc for a verbose local run⁸ |

¹ Not required when `SKIP_MICROSOFT_SIGN_IN=true`, which is the normal LOCAL and ingestion setting.

² The HMAC-SHA256 secret session cookies are signed and verified with (MCO-639). At least 32
bytes, checked at startup in every environment; generate one with `openssl rand -base64 48`.
LOCAL and the test suites use the constant `LOCAL_JWT_SECRET` in `ConfigLoader.kt` when it is
unset, so every worktree verifies every other worktree's cookie and a session survives switching
between them (localhost cookies are not port-scoped). That constant is public by being in the
source, so outside LOCAL the app refuses to start with it. Changing the secret signs everyone out
once. *(Until 2026-12-07 this was an RSA pair, `RSA_PRIVATE_KEY` / `RSA_PUBLIC_KEY`, and LOCAL
read a PEM pair that `mc-web/create-keys.sh` generated into `~/.config/seam/keys` and copied
into each checkout. Both are gone; `~/.config/seam/keys` can be deleted.)*

³ `getHost()` returns null in LOCAL, so the auth cookie is host-less and the OAuth redirect is
unused.

⁴ No default since MCO-333. It previously fell back to the literal `"evegul"`. With `DEMO_USER`
unset, demo sign-in fails closed and redirects to `/auth/sign-in?error=demo_sign_in_not_configured`.

⁵ Deliberately unset in production (decision recorded 2026-08-15). It is the sole gate on the
machine-facing `POST/DELETE /integrations/webhooks` routes, which are JWT-exempt — and which
**nothing currently calls**. The in-app Discord connect flow in world settings goes through
`CreateWebhookSubscriptionStep` directly, authenticated as a world admin, so the user-facing
integration does not depend on this. Unset means those two routes answer 503; set it only when you
want scripted subscription management. It is a machine-to-machine credential — generate it
(`openssl rand -base64 32`), do not choose it. Rotating is safe: nothing persists it, and existing
subscriptions carry their own separate per-delivery signing secret.

⁶ Set as a Fly secret and live in production. When absent, the Discord settings section renders a
"not configured" state rather than failing. It must equal `seam-discord`'s `SEAM_WEBHOOK_SECRET`:
it is the HMAC key the Discord subscriptions created from world settings sign with, so a mismatch
makes the bot reject every delivery with 401, and ten consecutive failures deactivate the
subscription. The value is **copied** into each subscription's `secret` when the channel is
connected, so rotating it changes nothing for existing subscriptions: they keep signing with the old
value until disconnected and reconnected.

⁷ Not required by the config loader — the app boots fine without it — but a **PR preview is
unreachable without it**, which is why the table says required for TEST. `SKIP_MICROSOFT_SIGN_IN`
is `true` on previews, so demo sign-in is the only door; unset, it fails closed per ⁴ and the
preview dead-ends at the sign-in page. This was the state of every preview between MCO-333 and
MCO-396: the code default was removed without adding the corresponding deployment value.

The preview's Neon branch is forked from production, so `DEMO_USER=evegul` lands in real worlds —
the reason previews are worth looking at. It is not a secret and is not exposed: the whole preview
sits behind `PREVIEW_PASSWORD` Basic Auth, and the fork is torn down with the app.

⁸ The only two variables **not** read by `readConfig` — logback resolves them itself when it parses
`logback.xml`, before any application code runs, so they cannot go through the loader. `LOG_LEVEL`
sets the root level (mostly third-party noise); `APP_LOG_LEVEL` sets `app.mcorg` separately,
because that is the one that turns on `ValidationSteps`' raw-parameter-value logging. Neither
should be below `INFO` in production — see MCO-337 and the comments in `logback.xml`.

⁹ Deliberately unset outside a worktree (MCO-476). The Dockerfile's `EXPOSE`, both `fly.toml`
`internal_port` values, the docs and the `verify` skill all assume 8080, and the Microsoft OAuth
`redirect_uri` registered in Azure is `http://localhost:8080/...` — so a worktree on another port
can only sign in through the demo bypass, which is the normal local path anyway. An unparseable
value is an error rather than a silent fall back to 8080: outside LOCAL that would bind a port the
platform is not routing to, which reads as "the deploy is down".

¹⁰ Unset is the right local default: the Discord settings section shows "not configured" and no
Discord subscription can be created. To work on that section, uncomment the pair in
`local.env.example` (`https://seam-discord.invalid` plus any secret). The callback-URL check rejects
localhost and private addresses, so no local listener can stand in for the Worker. `.invalid` never
resolves, so it passes the check and every delivery fails without reaching a real host. Ten
consecutive failures then deactivate the subscription, which is harmless locally. Never use the
production Worker URL or secret locally: local events would post to real Discord channels.
Outside `PRODUCTION` the pair also bounds delivery: the poller posts only to subscriptions under
this URL that carry this secret, so the production subscriptions a forked database carries are
never used unless the pair is production's own, and with the pair unset nothing is delivered at all (`documentation/webhook-contract.md`
→ "Outside production").

¹¹ The origin lock (MCO-274). Cloudflare adds it as the `X-Seam-Edge` header on every request it
forwards to `app.seam.gg`, and when it is set the app refuses anything without it — otherwise Fly
serves the app to anyone who skips Cloudflare, and the rate limits could be dodged by forging
`CF-Connecting-IP`. Unset in TEST and LOCAL, which are not behind Cloudflare; set it locally only to
exercise the gate. The Fly secret and the Cloudflare rule must hold the same value, and the rule
must exist **before** the secret is deployed, or every visitor is refused. Setup and rotation:
[rate-limiting.md](rate-limiting.md).

¹² The bucket uploaded files live in (MCO-776, [file-storage.md](file-storage.md)). LOCAL defaults
to the Garage container `start-db.sh` runs, whose keys are throwaway constants; outside LOCAL
there is no default, so nothing can fall back onto another environment's bucket. All four
production values are **Fly secrets, endpoint and bucket included**, though neither is secret: the
ingest machines (`ingest-machine.sh`, `prod.yml`'s scheduler) inherit app secrets but not
`fly.toml`'s `[env]`, and they run with `ENV=PRODUCTION`, so a value only in `[env]` would stop the
nightly ingest at startup. Previews use their own bucket, `seam-files-preview`, with an R2 token
scoped to it.

## Production database URLs: pooler vs direct

Three sites name the production database, and **two of them are deliberately different**:

| Site | Endpoint | Mode | Used by |
| --- | --- | --- | --- |
| `webapp/fly.toml` | `ep-withered-truth-a2d65fv7-pooler` | pooled (PgBouncer) | the web app |
| GitHub `production` var `DB_URL` | `ep-withered-truth-a2d65fv7` | direct | Flyway migrations, and the deployed `ingest-scheduler` machine |
| `webapp/scripts/ingest-machine.sh` | *derived from `fly.toml`, `-pooler` removed* | direct | the manual `--once` smoke test |

Same Neon compute (`br-sweet-base-a241rhcz`, the `master` branch), different connection modes.

**The rule: only the web app's request pool goes through the pooler.** Anything that holds a
session-scoped lock across statements goes direct: Flyway (an advisory lock on its schema-history
table for the whole migration) and the ingestion (advisory lock 7331 for the whole run). Through a
transaction pooler the backend can change between statements, and a client killed mid-run returns
its server session to the pool with the lock still held, which strands it (`IngestServerFiles.kt`,
the watchdog). The pooler also rejects startup parameters and does not see `ALTER DATABASE ... SET`
defaults (MCO-347, `Database.kt`). The direct host is the pooled host without `-pooler`, which is how
the scripts derive one from the other.

Worktrees follow the same rule. `worktree-db.sh` writes the branch's *pooled* URL to `local.env`, so
the worktree's app behaves like production's. `migrate-worktree.sh`, the provisioning-time migrate
in `worktree-db.sh`, and `ingest-locally.sh` strip `-pooler` for their own run.

The pool's startup line names the host and whether it is `pooled` or `direct`, so a run in the
logs can be attributed to one or the other.

`ingest-machine.sh` used to hardcode a third endpoint, `ep-icy-wood-a2vogqwy-pooler`, which no
longer exists; MCO-334 replaced that with a read of `fly.toml`, so the repo now spells the host
once. *(Until MCO-348 `--once` used that pooled value as it was, so the smoke test was not a
rehearsal of the nightly run, which goes direct.)*

## Adding a variable

1. Add the field to `Config` and read it in `readConfig()` (`ConfigLoader.kt`) — nowhere else calls
   `System.getenv`.
2. Mirror the field onto `AppConfig` and its `apply()`.
3. Add a row above.
4. Declare it wherever it needs to exist: `local.env.example`, `test.env`, `fly.toml`,
   `dev.fly.toml`, `prod.yml`, or as a Fly/GitHub secret.
5. Cover the new required/optional combinations in `ConfigLoaderTest`.
