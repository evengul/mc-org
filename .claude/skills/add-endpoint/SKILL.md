---
name: add-endpoint
description: Step-by-step template for creating a new HTTP endpoint in MC-ORG (handler, validation step, business logic step, route, auth plugin, tests, HTMX).
disable-model-invocation: true
---

# Add New HTTP Endpoint

Template for creating a new HTTP endpoint in MC-ORG.

## Step 1: Create the Handler Function

Location: `webapp/mc-web/src/main/kotlin/app/mcorg/presentation/handler/{Feature}Handler.kt`

**Standard Pattern (using handlePipeline):**

```kotlin
suspend fun ApplicationCall.handle{Action}{Feature}() {
    // 1. Extract inputs
    val parameters = this.receiveParameters()
    val user = this.getUser()
    val worldId = this.getWorldId()  // if world-scoped

    // 2. Build and execute pipeline
    handlePipeline(
        onSuccess = { result ->
            respondHtml(createHTML().div {
                id = "{feature}-result"
                // Success HTML fragment
            })
        }
        // onFailure is handled by default - logs and responds appropriately
    ) {
        val input = Validate{Feature}InputStep.run(parameters)
        val id = {Action}{Feature}Step(user.id, worldId).run(input)
        Get{Feature}ByIdStep.run(id)
    }
}
```

**Parallel Pattern (for multiple independent data fetches):**

```kotlin
suspend fun ApplicationCall.handleGet{Feature}Page() {
    val user = this.getUser()
    val worldId = this.getWorldId()

    handlePipeline(
        onSuccess = { (feature, relatedItems) ->
            respondHtml(pageShell(pageTitle = "Feature Page", user = user) {
                featurePage(feature, relatedItems)
            })
        }
    ) {
        val (feature, relatedItems) = parallel(
            { Get{Feature}ByIdStep.run(featureId) },
            { GetRelatedItemsStep.run(featureId) }
        )
        Pair(feature, relatedItems)
    }
}
```

## Step 2: Create Validation Step

```kotlin
object Validate{Feature}InputStep : Step<Parameters, AppFailure.ValidationError, Validated{Feature}Input> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, Validated{Feature}Input> {
        val errors = mutableListOf<ValidationFailure>()

        val name = input["name"]
        if (name.isNullOrBlank()) {
            errors.add(ValidationFailure.MissingParameter("name"))
        }

        return if (errors.isEmpty()) {
            Result.success(Validated{Feature}Input(name!!))
        } else {
            Result.failure(AppFailure.ValidationError(errors))
        }
    }
}

data class Validated{Feature}Input(val name: String)
```

## Step 3: Create Business Logic Step

```kotlin
class {Action}{Feature}Step(
    private val userId: Int,
    private val worldId: Int
) : Step<Validated{Feature}Input, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: Validated{Feature}Input): Result<AppFailure.DatabaseError, Int> {
        val insertStep = DatabaseSteps.update<Validated{Feature}Input>(
            sql = SafeSQL.insert("""
                INSERT INTO {features} (name, world_id, created_by, created_at, updated_at)
                VALUES (?, ?, ?, NOW(), NOW())
                RETURNING id
            """),
            parameterSetter = { stmt, inp ->
                stmt.setString(1, inp.name)
                stmt.setInt(2, worldId)
                stmt.setInt(3, userId)
            }
        )
        return insertStep.process(input)
    }
}
```

## Step 4: Add Route

Location: `webapp/mc-web/src/main/kotlin/app/mcorg/presentation/router/AppRouterV2.kt` (or appropriate router)

```kotlin
route("/{features}") {
    // Create
    post {
        call.handleCreate{Feature}()
    }

    route("/{featureId}") {
        install({Feature}ParamPlugin)  // if needed

        // Read
        get {
            call.handleGet{Feature}()
        }

        // Update
        put {
            call.handleUpdate{Feature}()
        }

        // Delete
        delete {
            call.handleDelete{Feature}()
        }
    }
}
```

## Step 5: Add Authorization Plugin (if needed)

For routes requiring specific roles, install the appropriate plugin:

```kotlin
route("/{features}") {
    install(WorldParamPlugin)
    install(WorldAdminPlugin)  // Requires Admin role

    post {
        call.handleCreate{Feature}()
    }
}
```

## Step 6: Write Tests

Location: `webapp/mc-web/src/test/kotlin/app/mcorg/.../{Feature}IT.kt`

New endpoints get integration tests: success, validation failure, auth failure.
Extend `WithUser` for auth context, use `DatabaseTestExtension` + `@Tag("database")`,
and `TestDataFactory` for fixtures. Load `/docs-testing` for the full patterns.

```kotlin
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class {Feature}IT : WithUser() {
    @Test
    fun `should create {feature} with valid input`() = testApplication {
        configureRoutes()

        val response = client.post("/worlds/$worldId/{features}") {
            contentType(ContentType.Application.FormUrlEncoded)
            setBody(listOf("name" to "Test {Feature}").formUrlEncode())
        }

        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `should reject {feature} with missing name`() = testApplication {
        // Validation failure — expect 400 / error fragment
    }

    @Test
    fun `should reject unauthenticated request`() = testApplication {
        // Auth failure — expect redirect / 401
    }
}
```

## Step 7: Add HTMX Integration (in templates)

```kotlin
// Form for creating
form {
    id = "create-{feature}-form"
    hxPost("/worlds/${worldId}/{features}")
    hxTarget("#create-{feature}-form")

    input(classes = "form-control") { name = "name" }
    button(classes = "btn btn--primary") { +"Create" }
}

// Delete button
button(classes = "btn btn--danger") {
    hxDeleteWithConfirm(
        url = "/worlds/${worldId}/{features}/${featureId}",
        title = "Delete {Feature}",
        confirmLabel = "Delete",          // the verb; docs-ia Q6 says which tier asks at all
        description = "Are you sure?",
        warning = "This cannot be undone."
    )
    +"Delete"
}
```

## Checklist

- [ ] Handler function created
- [ ] Validation step created
- [ ] Business logic step(s) created
- [ ] Route registered
- [ ] Authorization plugins installed (if needed)
- [ ] Tests written and passing
- [ ] HTMX attributes added to templates
- [ ] `mvn clean compile` passes
- [ ] `./webapp/scripts/test.sh --database` passes (NOT bare `mvn test` — it skips database-tagged ITs)
