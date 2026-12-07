package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaDifficulty
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.draft.CreateDraftStep
import app.mcorg.pipeline.idea.draft.DraftData
import app.mcorg.pipeline.idea.draft.RevertIdeaToDraftInput
import app.mcorg.pipeline.idea.draft.RevertIdeaToDraftStep
import app.mcorg.pipeline.idea.draft.DeleteDraftInput
import app.mcorg.pipeline.idea.draft.DeleteDraftStep
import app.mcorg.pipeline.idea.draft.GetDraftInput
import app.mcorg.pipeline.idea.draft.GetDraftStep
import app.mcorg.pipeline.idea.draft.GetDraftsStep
import app.mcorg.pipeline.idea.draft.UpdateDraftInput
import app.mcorg.pipeline.idea.draft.UpdateDraftStep
import app.mcorg.pipeline.idea.draft.handleCreateDraft
import app.mcorg.pipeline.idea.draft.handleDeleteDraft
import app.mcorg.pipeline.idea.draft.handleGetDraftList
import app.mcorg.pipeline.idea.draft.handleGetDraftWizard
import app.mcorg.pipeline.idea.draft.handlePublishDraft
import app.mcorg.pipeline.idea.draft.handleSaveDraftForm
import app.mcorg.pipeline.idea.draft.handleRevertIdeaToDraft
import app.mcorg.pipeline.idea.commonsteps.GetIdeaStep
import app.mcorg.pipeline.idea.commonsteps.GetIdeaProductionModesStep
import app.mcorg.pipeline.idea.draft.PublishDraftInput
import app.mcorg.pipeline.idea.draft.PublishDraftStep
import app.mcorg.presentation.plugins.AuthPlugin
import app.mcorg.presentation.plugins.IdeaParamPlugin
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.request.delete
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.extension.ExtendWith
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DraftLifecycleIT : WithUser() {

    @BeforeEach
    fun cleanDrafts() {
        runBlocking {
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.delete("DELETE FROM idea_drafts"),
                parameterSetter = { _, _ -> }
            ).process(Unit)
        }
    }

    // --- Unit-level step tests ---

    @Test
    fun `CreateDraftStep creates draft with BASIC_INFO stage`() = runBlocking {
        val result = CreateDraftStep(user.id).process(Unit)
        assertTrue(result is Result.Success)
        val draftId = result.value
        assertTrue(draftId > 0)

        val draft = GetDraftStep().process(GetDraftInput(draftId, user.id))
        assertTrue(draft is Result.Success)
        assertEquals("BASIC_INFO", draft.value.currentStage)
        assertEquals("{}", draft.value.data)
    }

    @Test
    fun `GetDraftsStep returns empty list when no drafts`() = runBlocking {
        val result = GetDraftsStep(user.id).process(Unit)
        assertTrue(result is Result.Success)
        assertEquals(emptyList(), result.value)
    }

    @Test
    fun `GetDraftsStep returns drafts ordered by updated_at DESC`() = runBlocking {
        val id1 = (CreateDraftStep(user.id).process(Unit) as Result.Success).value
        val id2 = (CreateDraftStep(user.id).process(Unit) as Result.Success).value

        val result = GetDraftsStep(user.id).process(Unit)
        assertTrue(result is Result.Success)
        val drafts = result.value
        assertEquals(2, drafts.size)
        // Most recently created is first
        assertEquals(id2, drafts[0].id)
        assertEquals(id1, drafts[1].id)
    }

    @Test
    fun `UpdateDraftStep merges stage data into JSONB`() = runBlocking {
        val draftId = (CreateDraftStep(user.id).process(Unit) as Result.Success).value

        val stageJson = """{"name":"Iron Farm","description":"Fast iron farm","difficulty":"MID_GAME"}"""
        val updateResult = UpdateDraftStep().process(
            UpdateDraftInput(draftId, user.id, stageJson, "AUTHOR_INFO")
        )
        assertTrue(updateResult is Result.Success)

        val draft = (GetDraftStep().process(GetDraftInput(draftId, user.id)) as Result.Success).value
        assertEquals("AUTHOR_INFO", draft.currentStage)
        assertContains(draft.data, "Iron Farm")
        assertContains(draft.data, "MID_GAME")
    }

    @Test
    fun `UpdateDraftStep merges rather than replaces data`() = runBlocking {
        val draftId = (CreateDraftStep(user.id).process(Unit) as Result.Success).value

        // Set name first
        UpdateDraftStep().process(
            UpdateDraftInput(draftId, user.id, """{"name":"My Build"}""", "AUTHOR_INFO")
        )

        // Add description — name should still be there
        UpdateDraftStep().process(
            UpdateDraftInput(draftId, user.id, """{"description":"A great build"}""", "VERSION_COMPATIBILITY")
        )

        val draft = (GetDraftStep().process(GetDraftInput(draftId, user.id)) as Result.Success).value
        assertContains(draft.data, "My Build")
        assertContains(draft.data, "A great build")
    }

    @Test
    fun `DeleteDraftStep deletes draft by owner`() = runBlocking {
        val draftId = (CreateDraftStep(user.id).process(Unit) as Result.Success).value

        val deleteResult = DeleteDraftStep().process(DeleteDraftInput(draftId, user.id))
        assertTrue(deleteResult is Result.Success)

        val getResult = GetDraftStep().process(GetDraftInput(draftId, user.id))
        assertTrue(getResult is Result.Failure)
    }

    @Test
    fun `DeleteDraftStep does not delete draft owned by other user`() = runBlocking {
        val draftId = (CreateDraftStep(user.id).process(Unit) as Result.Success).value
        val otherUser = createExtraUser("idea_creator")

        val deleteResult = DeleteDraftStep().process(DeleteDraftInput(draftId, otherUser.id))
        // Returns success (0 rows deleted) but draft still exists
        val draft = GetDraftStep().process(GetDraftInput(draftId, user.id))
        assertTrue(draft is Result.Success)
    }

    @Test
    fun `GetDraftStep returns NotFound for non-existent draft`() = runBlocking {
        val result = GetDraftStep().process(GetDraftInput(99999, user.id))
        assertTrue(result is Result.Failure)
    }

    // --- Integration / HTTP tests ---

    @Test
    fun `GET ideas-create redirects to new draft when no drafts exist`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val client = createClient { followRedirects = false }

        routing {
            install(AuthPlugin)
            route("/designs/create") {
                get { call.handleGetDraftList() }
            }
        }

        // A real redirect, because "New Idea" on the hub is an ordinary link. Answering 200 with
        // an HX-Redirect header rendered a blank page for anyone without drafts yet (MCO-310).
        val response = client.get("/designs/create") { addAuthCookie(this, ideaCreator) }
        assertEquals(HttpStatusCode.Found, response.status)
        val location = response.headers[HttpHeaders.Location]
        assertNotNull(location)
        assertContains(location, "/designs/drafts/")
        assertContains(location, "/edit")
    }

    @Test
    fun `GET ideas-create still answers HTMX with an HX-Redirect`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val client = createClient { followRedirects = false }

        routing {
            install(AuthPlugin)
            route("/designs/create") {
                get { call.handleGetDraftList() }
            }
        }

        val response = client.get("/designs/create") {
            addAuthCookie(this, ideaCreator)
            header("HX-Request", "true")
        }

        assertEquals(HttpStatusCode.OK, response.status)
        assertNotNull(response.headers["HX-Redirect"])
    }

    @Test
    fun `GET ideas-create shows draft list when drafts exist`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }
        // A draft only earns a place in the list once it holds something.
        runBlocking {
            UpdateDraftStep().process(
                UpdateDraftInput(draftId, ideaCreator.id, """{"name":"Half-written farm"}""", "BASIC_INFO")
            )
        }

        routing {
            install(AuthPlugin)
            route("/designs/create") {
                get { call.handleGetDraftList() }
            }
        }

        val response = client.get("/designs/create") { addAuthCookie(this, ideaCreator) }
        assertEquals(HttpStatusCode.OK, response.status)
        assertContains(response.bodyAsText(), "My drafts")
    }

    @Test
    fun `GET ideas-create reopens a blank draft instead of listing it (MCO-310)`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }
        val client = createClient { followRedirects = false }

        routing {
            install(AuthPlugin)
            route("/designs/create") {
                get { call.handleGetDraftList() }
            }
        }

        // Every blank draft is the same blank draft. Listing them produced a column of
        // indistinguishable "Untitled Draft" rows after a couple of aborted visits.
        val response = client.get("/designs/create") { addAuthCookie(this, ideaCreator) }
        assertEquals(HttpStatusCode.Found, response.status)
        assertContains(response.headers[HttpHeaders.Location]!!, "/designs/drafts/$draftId/edit")
    }

    @Test
    fun `POST ideas-create reuses a blank draft rather than making another (MCO-310)`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }

        routing {
            install(AuthPlugin)
            route("/designs/create") {
                post { call.handleCreateDraft() }
            }
        }

        val response = client.post("/designs/create") { addAuthCookie(this, ideaCreator) }
        assertContains(response.headers["HX-Redirect"]!!, "/designs/drafts/$draftId/edit")
        assertEquals(1, runBlocking { (GetDraftsStep(ideaCreator.id).process(Unit) as Result.Success).value.size })
    }

    @Test
    fun `GET ideas-create is open to a user without the publishing role (MCO-291)`() = testApplication {
        val client = createClient { followRedirects = false }

        routing {
            install(AuthPlugin)
            route("/designs/create") {
                get { call.handleGetDraftList() }
            }
        }

        // Creating is open to everyone now; only putting a design on the hub is privileged.
        val response = client.get("/designs/create") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.Found, response.status)
        assertNotNull(response.headers[HttpHeaders.Location])
    }

    @Test
    fun `POST ideas-create creates draft and redirects`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val client = createClient { followRedirects = false }

        routing {
            install(AuthPlugin)
            route("/designs/create") {
                post { call.handleCreateDraft() }
            }
        }

        val response = client.post("/designs/create") { addAuthCookie(this, ideaCreator) }
        assertEquals(HttpStatusCode.OK, response.status)
        val hxRedirect = response.headers["HX-Redirect"]
        assertNotNull(hxRedirect)
        assertContains(hxRedirect, "/designs/drafts/")
    }

    @Test
    fun `GET drafts-draftId-edit shows every field on one page (MCO-310)`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                get("/edit") { call.handleGetDraftWizard() }
            }
        }

        val response = client.get("/designs/drafts/$draftId/edit") { addAuthCookie(this, ideaCreator) }
        assertEquals(HttpStatusCode.OK, response.status)
        val body = response.bodyAsText()
        assertContains(body, "app-header")

        // Required fields up front...
        assertContains(body, "idea-form__required")
        assertContains(body, """name="name"""")
        assertContains(body, """name="category"""")
        // ...and the optional ones present in the same form rather than on later screens.
        assertContains(body, """name="versionRangeType"""")
        assertContains(body, """name="credit"""")

        // A nested <form> here would make the parser close the outer one early and orphan the
        // submit button — the fields would render but nothing could be submitted.
        assertEquals(1, Regex("<form").findAll(body).count())
    }

    @Test
    fun `POST drafts-draftId-save persists typed map fields`() = testApplication {
        // Ported from the deleted per-stage endpoint: the round trip it covered still matters, the
        // route it used does not.
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                post("/save") { call.handleSaveDraftForm() }
            }
        }

        val response = client.submitForm(
            url = "/designs/drafts/$draftId/save",
            formParameters = Parameters.build {
                append("category", "TNT")
                append("categoryData.specs.key[]", "TNT per piston")
                append("categoryData.specs.value[]", "10")
                append("categoryData.specs.key[]", "Remaining fuse")
                append("categoryData.specs.value[]", "21gt")
                // The form always carries a trailing blank row — it must not become an entry.
                append("categoryData.specs.key[]", "")
                append("categoryData.specs.value[]", "")
            }
        ) {
            addAuthCookie(this, ideaCreator)
            // "Save for later" posts via HTMX, which gets an HX-Redirect rather than a 302.
            header("HX-Request", "true")
        }

        assertEquals(HttpStatusCode.OK, response.status)

        val draft = runBlocking { (GetDraftStep().process(GetDraftInput(draftId, ideaCreator.id)) as Result.Success).value }
        val specs = Json.parseToJsonElement(draft.data)
            .jsonObject["categoryData"]!!.jsonObject["specs"]!!.jsonObject["value"]!!.jsonObject

        assertEquals(2, specs.size)
        assertEquals("10", specs["TNT per piston"]!!.jsonObject["value"]!!.jsonPrimitive.content)
        assertEquals("21gt", specs["Remaining fuse"]!!.jsonObject["value"]!!.jsonPrimitive.content)
    }

    @Test
    fun `DELETE drafts-draftId discards draft`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                delete { call.handleDeleteDraft() }
            }
        }

        val response = client.delete("/designs/drafts/$draftId") { addAuthCookie(this, ideaCreator) }
        assertEquals(HttpStatusCode.OK, response.status)

        // Draft should no longer exist
        val draft = runBlocking { GetDraftStep().process(GetDraftInput(draftId, ideaCreator.id)) }
        assertTrue(draft is Result.Failure)
    }

    @Test
    fun `draft persists across server restart (data survives in DB)`() = runBlocking {
        val draftId = (CreateDraftStep(user.id).process(Unit) as Result.Success).value

        UpdateDraftStep().process(
            UpdateDraftInput(draftId, user.id, """{"name":"Persistent Farm"}""", "AUTHOR_INFO")
        )

        // Simulate restart by re-querying
        val draft = (GetDraftStep().process(GetDraftInput(draftId, user.id)) as Result.Success).value
        assertContains(draft.data, "Persistent Farm")
        assertEquals("AUTHOR_INFO", draft.currentStage)
    }

    // --- Publish endpoint tests ---

    @Test
    fun `POST publish succeeds with complete draft and redirects to idea`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }
        runBlocking { populateCompleteDraft(draftId, ideaCreator.id) }

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                post("/publish") { call.handlePublishDraft() }
            }
        }

        val response = client.post("/designs/drafts/$draftId/publish") { addAuthCookie(this, ideaCreator) }
        assertEquals(HttpStatusCode.OK, response.status)
        val hxRedirect = response.headers["HX-Redirect"]
        assertNotNull(hxRedirect)
        assertContains(hxRedirect, "/designs/")

        // Draft should be deleted
        val draft = runBlocking { GetDraftStep().process(GetDraftInput(draftId, ideaCreator.id)) }
        assertTrue(draft is Result.Failure)
    }

    @Test
    fun `POST publish with incomplete draft returns 400 and draft still exists`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        // Create draft with only a name — missing required fields
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }
        runBlocking {
            UpdateDraftStep().process(
                UpdateDraftInput(draftId, ideaCreator.id, """{"name":"Incomplete Farm"}""", "BASIC_INFO")
            )
        }

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                post("/publish") { call.handlePublishDraft() }
            }
        }

        val response = client.post("/designs/drafts/$draftId/publish") { addAuthCookie(this, ideaCreator) }
        assertEquals(HttpStatusCode.BadRequest, response.status)

        // Draft should still exist
        val draft = runBlocking { GetDraftStep().process(GetDraftInput(draftId, ideaCreator.id)) }
        assertTrue(draft is Result.Success)
    }

    @Test
    fun `POST publish of an invalid form re-renders the form in place, with what is wrong (MCO-581)`() = testApplication {
        // The 422 used to be a bare re-rendered form that htmx swaps nowhere, so Save Idea did nothing.
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                post("/publish") { call.handlePublishDraft() }
            }
        }

        val response = client.submitForm(
            url = "/designs/drafts/$draftId/publish",
            formParameters = Parameters.build { append("name", "x") },
        ) {
            addAuthCookie(this, ideaCreator)
            header("HX-Request", "true")
        }
        val body = response.bodyAsText()

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(body, "type=\"partial\"")
        assertContains(body, "hx-target=\"#idea-form\"")
        assertContains(body, "callout--error")
        assertContains(body, "value=\"x\"", message = "the user's input stays in the form")
    }

    @Test
    fun `POST save without an answer to Who made it keeps no credit (MCO-453)`() = testApplication {
        // A blank credit used to be filled in with the person saving, crediting the sourcer with
        // a stranger's design.
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                post("/save") { call.handleSaveDraftForm() }
            }
        }

        client.submitForm(
            url = "/designs/drafts/$draftId/save",
            formParameters = Parameters.build {
                append("name", "Sourced farm")
                append("creditNames", "")
            },
        ) { addAuthCookie(this, ideaCreator) }

        val data = runBlocking { (GetDraftStep().process(GetDraftInput(draftId, ideaCreator.id)) as Result.Success).value.data }
        assertContains(data, "Sourced farm")
        assertFalse(data.contains("\"author\""), "no answer means no credit; was: $data")
    }

    @Test
    fun `POST save with I don't know stores the unknown author (MCO-453)`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                post("/save") { call.handleSaveDraftForm() }
            }
        }

        client.submitForm(
            url = "/designs/drafts/$draftId/save",
            formParameters = Parameters.build {
                append("name", "Sourced farm")
                append("credit", "unknown")
                // The hidden name field still posts; under "I don't know" it is ignored.
                append("creditNames", "Mossbottom")
            },
        ) { addAuthCookie(this, ideaCreator) }

        val data = runBlocking { (GetDraftStep().process(GetDraftInput(draftId, ideaCreator.id)) as Result.Success).value.data }
        assertContains(data, "app.mcorg.domain.model.idea.Author.Unknown")
        assertFalse(data.contains("Mossbottom"))
    }

    @Test
    fun `POST publish without an answer to Who made it says so in place (MCO-453)`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val draftId = runBlocking { (CreateDraftStep(ideaCreator.id).process(Unit) as Result.Success).value }

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                post("/publish") { call.handlePublishDraft() }
            }
        }

        val response = client.submitForm(
            url = "/designs/drafts/$draftId/publish",
            formParameters = Parameters.build { append("name", "Sourced farm") },
        ) {
            addAuthCookie(this, ideaCreator)
            header("HX-Request", "true")
        }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Say who made it, or that you don")
        // The section holding the question opens, so its message is not left out of sight.
        assertContains(body, Regex("""<details class="idea-form__section" open[^>]*>\s*<summary[^>]*>\s*<h2[^>]*>Versions and credit"""))
    }

    @Test
    fun `POST publish without the publishing role yields a PRIVATE idea (MCO-291)`() = testApplication {
        val draftId = runBlocking { (CreateDraftStep(user.id).process(Unit) as Result.Success).value }
        runBlocking { populateCompleteDraft(draftId, user.id) }

        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                post("/publish") { call.handlePublishDraft() }
            }
        }

        // `user` has no publishing role — that no longer blocks turning a draft into an idea, it
        // only keeps the result off the community hub.
        val response = client.post("/designs/drafts/$draftId/publish") { addAuthCookie(this) }
        assertEquals(HttpStatusCode.OK, response.status)

        val ideaId = response.headers["HX-Redirect"]!!.substringAfterLast('/').toInt()
        val idea = runBlocking { (GetIdeaStep.process(ideaId) as Result.Success).value }
        assertEquals(IdeaVisibility.PRIVATE, idea.visibility)
    }

    @Test
    fun `POST publish without authentication returns redirect`() = testApplication {
        routing {
            install(AuthPlugin)
            route("/designs/drafts/{draftId}") {
                post("/publish") { call.handlePublishDraft() }
            }
        }

        val client = createClient { followRedirects = false }
        val response = client.post("/designs/drafts/1/publish")
        assertEquals(HttpStatusCode.Found, response.status)
    }

    // --- Revert endpoint tests ---

    @Test
    fun `POST revert by owner returns clientRedirect to draft`() = testApplication {
        val ideaCreator = createExtraUser("idea_creator")
        val ideaId = runBlocking { createIdea("Iron Farm", IdeaCategory.FARM, ideaCreator.id) }

        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                route("/revert") {
                    post { call.handleRevertIdeaToDraft() }
                }
            }
        }

        val response = client.post("/designs/$ideaId/revert") { addAuthCookie(this, ideaCreator) }
        assertEquals(HttpStatusCode.OK, response.status)
        val hxRedirect = response.headers["HX-Redirect"]
        assertNotNull(hxRedirect)
        assertContains(hxRedirect, "/designs/drafts/")
        assertContains(hxRedirect, "/edit")
    }

    @Test
    fun `POST revert by non-owner returns 403`() = testApplication {
        val owner = createExtraUser("idea_creator")
        val other = createExtraUser("idea_creator")
        val ideaId = runBlocking { createIdea("Iron Farm", IdeaCategory.FARM, owner.id) }

        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                route("/revert") {
                    post { call.handleRevertIdeaToDraft() }
                }
            }
        }

        val response = client.post("/designs/$ideaId/revert") { addAuthCookie(this, other) }
        assertEquals(HttpStatusCode.Forbidden, response.status)
    }

    @Test
    fun `POST revert without authentication returns redirect`() = testApplication {
        val owner = createExtraUser("idea_creator")
        val ideaId = runBlocking { createIdea("Iron Farm", IdeaCategory.FARM, owner.id) }

        routing {
            install(AuthPlugin)
            route("/designs/{ideaId}") {
                install(IdeaParamPlugin)
                route("/revert") {
                    post { call.handleRevertIdeaToDraft() }
                }
            }
        }

        val unauthClient = createClient { followRedirects = false }
        val response = unauthClient.post("/designs/$ideaId/revert")
        assertEquals(HttpStatusCode.Found, response.status)
    }

    @Test
    fun `reverting an idea to a draft carries its production modes (MCO-412)`() = runBlocking {
        // Publishing the draft replaces the idea wholesale — replaceIdeaProductionModes opens with
        // an unconditional DELETE — so anything missing from the draft is not "left alone", it is
        // deleted. Editing a description used to wipe every rate the farm had, with no warning and
        // nothing in the form to show it had happened.
        val ideaId = createIdea("Ice Farm", IdeaCategory.FARM)
        addProductionMode(ideaId, "Max speed", 0, "minecraft:ice" to 71000)
        addProductionMode(ideaId, "Slowed", 1, "minecraft:ice" to 18000, "minecraft:packed_ice" to null)

        val draftId = (RevertIdeaToDraftStep().process(RevertIdeaToDraftInput(ideaId, user.id)) as Result.Success).value
        val draft = GetDraftStep().process(GetDraftInput(draftId, user.id)).getOrNull()
        assertNotNull(draft)

        val modes = Json { ignoreUnknownKeys = true; isLenient = true }
            .decodeFromString(DraftData.serializer(), draft.data).productionModes.orEmpty()

        assertEquals(listOf("Max speed", "Slowed"), modes.map { it.name }, "modes come back in the author's order")
        assertEquals(mapOf("minecraft:ice" to 71000), modes[0].rates)
        // An unmeasured rate has to survive as null: 0 means "makes none of it", and the whole
        // point of MCO-412's nullable column was that those are different facts.
        assertEquals(mapOf("minecraft:ice" to 18000, "minecraft:packed_ice" to null), modes[1].rates)
    }

    @Test
    fun `reverting an idea that produces nothing leaves productionModes out`() = runBlocking {
        val ideaId = createIdea("Storage Hall", IdeaCategory.STORAGE)

        val draftId = (RevertIdeaToDraftStep().process(RevertIdeaToDraftInput(ideaId, user.id)) as Result.Success).value
        val draft = GetDraftStep().process(GetDraftInput(draftId, user.id)).getOrNull()
        assertNotNull(draft)

        val modes = Json { ignoreUnknownKeys = true; isLenient = true }
            .decodeFromString(DraftData.serializer(), draft.data).productionModes

        assertNull(modes, "most builds produce nothing; the key should simply be absent")
    }

    @Test
    fun `editing a published idea and publishing it again keeps what it produces (MCO-412)`() = runBlocking {
        // The whole round trip, because the two halves fail independently: revert has to copy the
        // modes into the draft, and publish has to write back what the draft carries. Miss either
        // and a farm loses its rates to an unrelated edit.
        val ideaId = createIdea("Ice Farm", IdeaCategory.FARM)
        addProductionMode(ideaId, "Max speed", 0, "minecraft:ice" to 71000)
        addProductionMode(ideaId, "Slowed", 1, "minecraft:packed_ice" to null)

        val draftId = (RevertIdeaToDraftStep().process(RevertIdeaToDraftInput(ideaId, user.id)) as Result.Success).value
        val draft = GetDraftStep().process(GetDraftInput(draftId, user.id)).getOrNull()
        assertNotNull(draft)
        val publishedId = (PublishDraftStep().process(PublishDraftInput(draft, user.id)) as Result.Success).value

        val modes = GetIdeaProductionModesStep(publishedId).process(Unit).getOrNull()
        assertNotNull(modes)
        assertEquals(listOf("Max speed", "Slowed"), modes.map { it.name })
        assertEquals(mapOf("minecraft:ice" to 71000), modes[0].rates)
        assertEquals(mapOf("minecraft:packed_ice" to null), modes[1].rates)
    }

    // --- Helpers ---

    private suspend fun addProductionMode(ideaId: Int, name: String, position: Int, vararg rates: Pair<String, Int?>) {
        val modeId = (
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.insert(
                    "INSERT INTO idea_production_modes (idea_id, name, position) VALUES (?, ?, ?) RETURNING id"
                ),
                parameterSetter = { stmt, _ ->
                    stmt.setInt(1, ideaId)
                    stmt.setString(2, name)
                    stmt.setInt(3, position)
                }
            ).process(Unit) as Result.Success
            ).value

        rates.forEach { (itemId, rate) ->
            DatabaseSteps.update<Unit>(
                sql = SafeSQL.insert(
                    "INSERT INTO idea_production_rates (mode_id, item_id, rate_per_hour) VALUES (?, ?, ?)"
                ),
                parameterSetter = { stmt, _ ->
                    stmt.setInt(1, modeId)
                    stmt.setString(2, itemId)
                    if (rate == null) stmt.setNull(3, java.sql.Types.INTEGER) else stmt.setInt(3, rate)
                }
            ).process(Unit)
        }
    }

    private fun createIdea(name: String, category: IdeaCategory, createdBy: Int = user.id): Int = runBlocking {
        val result = DatabaseSteps.update<Unit>(
            sql = SafeSQL.insert(
                """
                INSERT INTO ideas (
                    name, description, category, author, difficulty,
                    minecraft_version_range, category_data, created_by,
                    rating_average, rating_count
                ) VALUES (?, ?, ?, ?::jsonb, ?, ?::jsonb, '{}', ?, 0.0, 0)
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { stmt, _ ->
                stmt.setString(1, name)
                stmt.setString(2, "Test description for $name")
                stmt.setString(3, category.name)
                stmt.setString(
                    4,
                    """{"name": "evegul", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}"""
                )
                stmt.setString(5, IdeaDifficulty.MID_GAME.name)
                stmt.setString(
                    6,
                    """{"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"}"""
                )
                stmt.setInt(7, createdBy)
            }
        ).process(Unit)
        (result as Result.Success).value
    }

    private suspend fun populateCompleteDraft(draftId: Int, userId: Int) {
        val completeData = """
            {
                "name": "Iron Farm",
                "description": "A fast iron farm using villagers and golems",
                "difficulty": "MID_GAME",
                "category": "FARM",
                "author": {"type": "app.mcorg.domain.model.idea.Author.SingleAuthor", "name": "evegul"},
                "versionRange": {"type": "app.mcorg.domain.model.minecraft.MinecraftVersionRange.Unbounded"},
                "categoryData": {
                    "howToUse": {"type": "app.mcorg.domain.model.idea.schema.CategoryValue.TextValue", "value": "Place and wait"},
                    "playersRequired": {"type": "app.mcorg.domain.model.idea.schema.CategoryValue.TextValue", "value": "1"}
                }
            }
        """.trimIndent()
        UpdateDraftStep().process(UpdateDraftInput(draftId, userId, completeData, "REVIEW"))
    }
}
