# mc-web

HTTP layer — Ktor routes, handlers, Kotlin HTML templates, database access, auth, and Flyway migrations. This is the application's entry point and the only module with framework/infrastructure dependencies.

## Purpose

Wires everything together: HTTP routing, authentication, database access, server-side HTML rendering, and all business pipeline steps.

## Tech

- Depends on: all other modules (`mc-domain`, `mc-pipeline`, `mc-data`, `mc-nbt`, `mc-engine`)
- Ktor (Netty; version in `mc-bom/pom.xml`), Kotlin HTML DSL, HTMX
- PostgreSQL (HikariCP connection pool), Flyway migrations
- Auth: JWT + Microsoft OAuth
- Test: Testcontainers (PostgreSQL), WireMock, MockK, Ktor test host
- Maven build; JVM target is `java.version` in `webapp/pom.xml`
- Entry point: `app.mcorg.ApplicationKt`

## Structure

```
api/                 — `/api/v1` JSON API for Seam Notebook (bearer + reporter tokens) — the one
                       exception to "HTML only"
config/              — App configuration, API providers, cache management
domain/idea/         — Idea-specific domain extensions
pipeline/
  admin/             — Admin pipeline steps
  auth/              — Authentication pipeline (Microsoft OAuth -> Minecraft profile)
  failure/           — Shared failure types (AppFailure, ValidationFailure)
  idea/              — Idea CRUD pipelines (create, read, filter, rate, comment)
  invitation/        — Invitation pipeline steps
  minecraftfiles/    — File upload processing (litematica parsing)
  notification/      — Notification pipeline steps
  profile/           — User profile pipelines
  project/           — Project CRUD, settings, resources, dependencies
  resources/         — Resource management pipelines
  task/              — Task pipeline steps
  world/             — World CRUD, settings, members, invitations, roadmap
event/               — In-process event bus: domain events published by handlers, derived events
                       re-published by DerivedEventConsumer (rules in SeamEvent.kt's KDoc)
webhook/             — Outbox fan-out of events to subscribers; wire contract is
                       documentation/webhook-contract.md
presentation/
  consts/            — Route constants
  handler/           — HTTP route handlers (one per feature area)
  plugins/           — Ktor plugins (auth, role-based access)
  router/            — Route registration
  security/          — Security utilities
  templated/         — Kotlin HTML templates
    common/          — Reusable components (buttons, forms, modals, tabs, breadcrumbs, etc.)
    idea/            — Idea page templates
    profile/         — Profile templates
    project/         — Project templates
    utils/           — Template utilities
  utils/             — Response helpers, URL utilities
```

## Critical Rules

**Imports:** `import kotlinx.html.stream.createHTML` — NEVER `import kotlinx.html.createHTML`

**Responses:** All responses are HTML fragments — NEVER JSON. The one carve-out is `api/` (`/api/v1`,
the mod's JSON API, MCO-235); it does not license JSON anywhere else.

**Auth:** Authorization via Ktor plugins at route level — NEVER inside pipelines

**SQL:** Use `SafeSQL.select/insert/update/delete/with()` — NEVER constructor or string interpolation.
`SafeSqlSourceScanTest` fails the build on an interpolated or non-literal SQL text; the only way
past it is an allowlist entry stating why the spliced value cannot carry request input.

**Styles:** Use CSS utility classes — NEVER inline `style =`

**Logging:** NEVER `println` outside `cli/` (CI fails the build). NEVER pass an exception to a
logger when its message can carry data — kotlinx-serialization appends the JSON input, PostgreSQL
appends `DETAIL: Key (col)=(value)`. See [documentation/logging.md](../../documentation/logging.md).

**API token lifetime:** both `/api/v1` bearer kinds (player `api_token`, `reporter_token`) expire
`ApiCrypto.TOKEN_IDLE_LIFETIME_DAYS` (90) days after their last use, and use slides it — a player
token on every authenticated call, a reporter token on each contents push (its heartbeat; reading
tags does not slide it). `expires_at` is NOT NULL on both tables: there is no "never expires". A
token past its lifetime gets `401 invalid_token`, which the mod reads as "re-link", so a token
lookup that *errors* gets `503 unavailable` instead, never the 401 (MCO-806). A reporter token
is *not* revoked when the admin who minted it is demoted (MCO-556): the lifetime bounds a stale copy,
and world settings shows each token's minter, last sweep and expiry. A **global ban** of the minter
does stop it (MCO-791): `ApiReporterAuthPlugin` runs the ban gate against `created_by`, so the push
gets 403 until another admin mints a new token. A ban is not a demotion — a demoted admin is still a
trusted member, a banned user is not. **Removing** the minter from the world does not stop it either:
the auth plugin does not check membership, so a removal never silently stops a world's reporter.
Revoking a removed member's tokens is a choice made in the removal flow (MCO-807).

**Secret-bearing types:** any data class holding a token, a bearer or HMAC secret, a verbatim
upstream response body, or user-authored content (a filename, a claim value read from a request, free
text a user typed) needs an explicit `toString()` using `app.mcorg.logging.redacted(...)`. The
compiler-generated `toString()` prints every field, so a type without one is a single
`logger.debug("$thing")` away from leaking. Add a case to `RedactionTest` when you add a type.

## Database

- Migrations: `src/main/resources/db/migration/` (Flyway naming: `V{n}__{description}.sql`).
  They run out of band (`migrate-*.sh`, `mvn flyway:migrate` in CI); the app **validates** the
  schema at boot (`config/SchemaValidation.kt`) and refuses to start when a migration on the
  classpath has not been applied.
- Access via `SafeSQL` and `DatabaseSteps` only. `DatabaseSteps` runs every JDBC call on
  `Dispatchers.IO` — never touch a `Connection` from a handler or step yourself. Each of Ktor's
  few call threads serves every connection pinned to it, and JDBC blocks it (MCO-551, MCO-602).
- Row mapping: a row shape read by more than one query gets a named `ResultSet.toX()` extension
  in the feature's `extractors/` file; an inline `resultMapper` lambda is fine for a shape read
  in one place.
- Connection pool: HikariCP (`config/Database.kt`; the timeouts are documented in place)
- **Pooled vs direct (MCO-348):** production's app connects through Neon's pooler (PgBouncer,
  transaction mode). Anything that holds session state across statements must not: Flyway and
  the ingestion both hold a session advisory lock for their whole run, and through the pooler a
  killed client hands its server session back to the pool with the lock still held. They run on
  the direct endpoint everywhere, including in worktrees. Any new job that relies on a long-held lock,
  a session `SET` or `LISTEN` belongs with them. Startup parameters are rejected by the
  pooler outright. The full table is in `documentation/configuration.md` § pooler vs direct.

## Build

```bash
cd webapp && mvn compile -pl mc-web
mvn test -pl mc-web
```

## Tests

- **Unit tests**: Pipeline step tests with MockK
- **Integration tests**: `*IT.kt` files using Ktor test host + Testcontainers PostgreSQL + WireMock
- **Test helpers**: `WithUser` for authenticated test contexts, `TestDataFactory` for fixtures
- **Database tests**: `DatabaseTestExtension` provides a fresh Testcontainers PostgreSQL per test class

## Skills

Project-specific skills provide detailed guidance for mc-web development. The `docs-*` reference skills are
auto-loaded by Claude when the task matches their description (they are not user-invocable slash commands).
The action commands below are slash-invocable workflows.

**Reference docs (auto-loaded):**

| Skill              | Auto-loads when...                                        |
|--------------------|-----------------------------------------------------------|
| `docs-development` | Pipeline steps, `handlePipeline`, DB ops, validation      |
| `docs-architecture`| Domain model, file structure, plugin chain, route setup   |
| `docs-frontend`    | DSL component functions, CSS classes, design tokens, layout, page shell — writing/editing templates |
| `docs-product`     | Design system tokens, component patterns, motion, mobile behaviour — UI review and design intent |
| `docs-htmx`        | HTMX helper functions, `hx*` attributes, HTMX patterns    |
| `docs-business`    | Business rules, roles, project stages, workflows          |
| `docs-troubleshoot`| Debugging errors, compile failures                        |
| `docs-testing`     | Writing or running tests (unit, integration, pipeline)    |

**Action commands (slash-invocable):**

| Slash command   | Use when...                 |
|-----------------|-----------------------------|
| `/add-endpoint` | Creating a new HTTP endpoint|
| `/add-migration`| Adding a database migration |
| `/add-step`     | Creating a new pipeline Step|
