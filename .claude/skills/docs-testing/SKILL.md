---
name: docs-testing
description: Test patterns reference for MC-ORG. Load any time tests should be written or run — unit tests, integration tests, pipeline step tests, fake API providers, assertions, running the test suite. Covers testApplication setup, auth mocking via WithUser, DatabaseTestExtension, request/assertion patterns, test file organization, and JUnit 5 gotchas.
user-invocable: false
---

# Testing Reference

## File Organization

```
webapp/mc-web/src/test/kotlin/app/mcorg/   (other modules have their own src/test/)
├── test/                          # Shared utilities
│   ├── WithUser.kt                # Base class for auth — extend this
│   ├── postgres/
│   │   └── DatabaseTestExtension.kt  # JUnit 5 extension (TestContainers)
│   ├── fixtures/
│   │   └── TestDataFactory.kt     # Object factories
│   └── utils/
│       └── TestUtils.kt           # Pipeline/Result assertion helpers
├── domain/                        # Unit tests (no DB, no HTTP)
├── presentation/handler/          # Integration tests (*IT.kt)
└── nbt/                           # Minecraft file format tests
```

**Naming:** `*IT.kt` = integration test (uses `testApplication` + DB). `*Test.kt` = unit test.

---

## Integration Test Setup

Integration tests that hit the database (Testcontainers PostgreSQL) are tagged `@Tag("database")`.
Run with `./webapp/scripts/test.sh --database`.

```kotlin
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class MyFeatureIT : WithUser() {

    @Test
    fun `should do something`() = testApplication {
        routing {
            install(AuthPlugin)
            install(WorldParamPlugin)
            route("/worlds/{worldId}") {
                get { call.handleMyThing() }
            }
        }

        val response = client.get("/worlds/1") {
            addAuthCookie(this)
        }
        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "expected-content")
    }
}
```

**Key rules for database tests:**
- `@Tag("database")` is required — without it the test is excluded from `--database` runs and
  will fail in the default unit test run (no DB available)
- `@TestInstance(PER_CLASS)` is required to share the lazy `user` from `WithUser`
- `@ExtendWith(DatabaseTestExtension::class)` starts Testcontainers PostgreSQL + runs Flyway
- Do NOT call `createClient { followRedirects = false }` in a setup function —
  just use `client` directly inside `testApplication` (Ktor test host provides it)
- Install only the plugins your route actually needs — don't copy the full plugin stack

---

## WithUser — Auth Helper Base Class

Extend `WithUser` to get:

```kotlin
// Default test user (lazy, created once per class)
val user: TokenProfile  // id, uuid, minecraftUsername, roles

// Create additional users with optional roles
val admin = createExtraUser("superadmin")
val banned = createExtraUser("banned")

// Add auth cookie to any request builder
client.get("/path") {
    addAuthCookie(this)            // uses default user
    addAuthCookie(this, admin)     // uses specific user
}
```

---

## HTTP Requests

```kotlin
// GET
val response = client.get("/worlds/1") {
    addAuthCookie(this)
}

// POST with form data
val response = client.post("/worlds/1/projects") {
    addAuthCookie(this)
    contentType(ContentType.Application.FormUrlEncoded)
    setBody(Parameters.build {
        append("name", "My Project")
        append("description", "Description text")
    }.formUrlEncode())
}

// DELETE
val response = client.delete("/worlds/1/projects/42") {
    addAuthCookie(this)
}
```

---

## Assertions

```kotlin
// Status codes
assertEquals(HttpStatusCode.OK, response.status)
assertEquals(HttpStatusCode.Found, response.status)       // redirect
assertEquals(HttpStatusCode.Forbidden, response.status)   // 403
assertEquals(HttpStatusCode.NotFound, response.status)    // 404

// Body
val body = response.bodyAsText()
assertContains(body, "alert-dialog--success")
assertContains(body, "Project created")

// Redirect location
assertEquals("/worlds/1", response.headers["Location"])
```

---

## Result / Pipeline Assertions

```kotlin
// From TestUtils
val value = TestUtils.executeAndAssertSuccess(MyStep, input)
val error = TestUtils.executeAndAssertFailure<ValidationError>(MyStep, badInput)

// Manual
when (val result = MyStep.process(input)) {
    is Result.Success -> assertEquals(expected, result.value)
    is Result.Failure -> fail("Expected success, got: ${result.error}")
}
```

---

## Faking Outbound HTTP

Two mechanisms, chosen by what the test is about (MCO-552):

- **`useFakeProvider`** — for a *step's own logic*: how it maps a response body into a domain
  value and which `ApiError` each branch produces. `XboxAuthApiConfig.useFakeProvider { _, _ ->
  Result.success(json) }` swaps in `FakeApiProvider`, which never opens a socket; the body still
  goes through `deserializeJson`, so parsing is exercised, but nothing about the client is —
  retry, timeouts, headers, rate limiting. It mutates a global config `object`, so
  **`resetProvider()` in `@AfterEach`** or the next test class inherits the fake.
- **WireMock** (`@WireMockTest`) — for anything that lives on the client or on the wire: retry
  counts, timeout behaviour, the headers actually sent, the webhook POST's body and signature, a
  whole sign-in chain end to end. Point the real client at the WireMock port either with
  `DefaultApiProvider(TestApiConfig(info.httpBaseUrl))` (unit-level, `ApiRetryIT`) or by setting
  the `AppConfig.*BaseUrl` the step reads (`MicrosoftSignInIT`); a webhook test puts
  `info.httpBaseUrl` in the subscription's callback URL (`WebhookDeliveryIT`). A test that
  asserts "was retried twice" or "sent `User-Agent`" with a fake provider proves nothing — the
  fake has no client.

Neither mocks `HttpClient` itself, and there is no `MockEngine` in the tree; keep it that way.

---

## Database in Tests

Tests use **TestContainers** (PostgreSQL). Flyway migrations run automatically before tests.

```kotlin
// Clean between tests if needed
DatabaseTestExtension.cleanDatabase()

// Direct SQL (use sparingly — prefer pipeline steps)
DatabaseTestExtension.executeSQL("""
    INSERT INTO world (name, version, created_at) VALUES ('Test', '1.20.4', NOW())
""")

// Via DatabaseSteps (preferred)
DatabaseSteps.update<Unit>(
    sql = SafeSQL.insert("INSERT INTO world (name, version, created_at) VALUES (?, ?, NOW())"),
    parameterSetter = { stmt, _ ->
        stmt.setString(1, "Test World")
        stmt.setString(2, "1.20.4")
    }
).process(Unit)
```

---

## Running Tests

Use `webapp/scripts/test.sh` — it handles key generation, compilation, and test execution.

```bash
./webapp/scripts/test.sh                          # Unit tests only (no Docker required)
./webapp/scripts/test.sh --database               # + database tests (requires Docker)
./webapp/scripts/test.sh --integration            # + integration tests (requires Docker + app running)
./webapp/scripts/test.sh --exclude-unit-tests --database  # Database tests only
```

Each invocation compiles once: with both tiers, mc-web's `database-tests` surefire execution runs the
tagged tests after the unit tests in the same build. mc-web tests run in two forks, each with its own
PostgreSQL container (see `DatabaseTestExtension`); `-- -Dsurefire.forkCount=1` serialises them when
chasing an ordering bug. New IT tests tagged `@Tag("database")`
are picked up automatically by `--database`.

**No Docker, no database tier — and that is not a blocker.** Check `docker info` before
reaching for `--database`; if it is down, `sudo service docker start` (passwordless here). If
Docker still is not available — a sandboxed subagent, a cloud session — *write* the
`@Tag("database")` IT but do not try to run it. Gate locally on `mvn clean compile` plus the unit
tier, push, and let CI's `integration-tests` job run it: that job is the database-test oracle on
every PR. Do not try to reproduce a DB-tier failure without Testcontainers — read the CI log
instead. An agent that tried once looped on it and left `DBG` printlns in production code
(which `println` outside `cli/` now fails the build for anyway).

---

## Common Pitfalls

- **`followRedirects = false`** — always set this so you can assert on 302 responses
- **`@TestInstance(PER_CLASS)`** — required when using `WithUser` to share the lazy `user` instance
- **`@ExtendWith(DatabaseTestExtension::class)`** — required for any test that touches the DB or auth (auth requires the DB)
- **Install only the plugins your test needs** — don't blindly install everything or tests become opaque
- **`addAuthCookie(this)`** takes the `HttpRequestBuilder` as receiver — pass `this` inside the request block
- **JUnit 5 silently skips `@Test` methods with non-Unit return types.** Kotlin expression-body functions like
  `@Test fun `foo`() = runBlocking { … assertIs<Foo>(x) }` inherit the return type of the last expression — if
  that expression returns anything other than `Unit` (e.g. `assertIs`, `assertNotNull`, `assertIs<Failure>(result)`),
  surefire quietly drops the test from discovery with no error. It just doesn't run. Fix by wrapping in a block body:
  ```kotlin
  @Test
  fun `foo`() {
      runBlocking {
          // ...
          assertIs<Result.Failure<...>>(result)
      }
  }
  ```
  Sanity-check the surefire XML report (`target/surefire-reports/TEST-*.xml`) if your test count doesn't match the
  number of `@Test` annotations.
