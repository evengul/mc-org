package app.mcorg.presentation.handler.idea

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.idea.DesignVersionsJson
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.config.CacheManager
import app.mcorg.domain.model.idea.Author
import app.mcorg.domain.model.idea.IdeaCategory
import app.mcorg.domain.model.idea.IdeaModeKind
import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.idea.CreateIdeaStep
import app.mcorg.pipeline.idea.commonsteps.GetIdeaProductionModesStep
import app.mcorg.pipeline.idea.commonsteps.GetIdeaStep
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.DesignFormProductionMode
import app.mcorg.pipeline.idea.form.GetDesignFormDataStep
import app.mcorg.presentation.plugins.configureStatusStaticRouter
import app.mcorg.presentation.router.configureAppRouter
import app.mcorg.test.WithUser
import app.mcorg.test.postgres.DatabaseTestExtension
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.submitForm
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.patch
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.ParametersBuilder
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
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
import kotlin.test.fail

/**
 * MCO-640 — a private design is the draft.
 *
 * One Save, which works once a design has a name and a category; editing in place, with the design
 * visible throughout; and a short list of what sharing needs (a material list, a version range its
 * author chose, and an answer to "Who made it"), named wherever it stops something.
 *
 * Driven through the real router, so the route plugins (IdeaEditorPlugin, IdeaPublisherPlugin,
 * IdeaVisibilityPlugin) are part of what is tested.
 */
@Tag("database")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@ExtendWith(DatabaseTestExtension::class)
class DesignSaveIT : WithUser() {

    // --- Saving ----------------------------------------------------------------------------------

    @Test
    fun `New design is a blank form with one Save`() = testApplication {
        val body = app().get("/designs/create") { addAuthCookie(this) }
            .also { assertEquals(HttpStatusCode.OK, it.status) }
            .bodyAsText()

        assertContains(body, "hx-post=\"/designs/create\"")
        assertFalse(body.contains("Save for later"), "one Save, no second lesser one")
        assertFalse(body.contains("/drafts"), "no draft routes are linked")
        assertEquals(1, Regex("<form").findAll(body).count(), "a nested form orphans the submit button")
        // Nothing is answered for the author: no difficulty and no version range are picked.
        assertTrue(Regex("""<option value="" selected[^>]*>Not set</option>""").containsMatchIn(body), "difficulty starts as Not set")
        assertTrue(!Regex("""name="worksIn"[^>]*checked""").containsMatchIn(body), "neither All nor Some versions is pressed (VA1)")
    }

    /** MCO-454 and MCO-484: ranges, their qualifiers, the note and the duping boxes, saved and drawn again. */
    @Test
    fun `Works in ranges, the note and duping are saved and drawn back on the form`() = testApplication {
        val author = createExtraUser()
        val client = app()
        val response = client.submitForm(
            url = "/designs/create",
            formParameters = form(
                "name" to "Piglin farm", "category" to "FARM",
                "worksIn" to "some",
                "versionRange[0][from]" to "1.21.0", "versionRange[0][to]" to "", "versionRange[0][changes]" to "published",
                "versionRange[1][from]" to "1.13.0", "versionRange[1][to]" to "1.20.6", "versionRange[1][changes]" to "changes",
                "versionNote" to "Before 1.21 there is no crafter.",
                "dupesBlocks" to "on",
            ),
        ) { addAuthCookie(this, author); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        val ideaId = Regex("""^/designs/(\d+)$""").find(response.headers["HX-Redirect"].orEmpty())?.groupValues?.get(1)?.toInt()
        assertNotNull(ideaId)
        val stored = idea(ideaId)
        assertEquals(
            DesignVersions.Some(
                listOf(
                    VersionSpan(MinecraftVersion.Release(1, 21, 0), null),
                    VersionSpan(MinecraftVersion.Release(1, 13, 0), MinecraftVersion.Release(1, 20, 6), withChanges = true),
                ),
                note = "Before 1.21 there is no crafter.",
            ),
            stored.worksIn,
        )
        assertTrue(stored.dupesBlocks)
        assertTrue(!stored.dupesTnt)

        val formPage = client.get("/designs/$ideaId/edit") { addAuthCookie(this, author) }.bodyAsText()
        assertTrue(Regex("""name="worksIn"[^>]*value="some"[^>]*checked|name="worksIn"[^>]*checked[^>]*value="some"""").containsMatchIn(formPage))
        assertTrue(Regex("""name="versionRange\[1]\[changes]"[^>]*value="changes"[^>]*checked""").containsMatchIn(formPage))
        assertContains(formPage, "1.21+, 1.13–1.20.6 with changes · credit not set")
        assertContains(formPage, ">Before 1.21 there is no crafter.<")
        assertTrue(Regex("""name="dupesBlocks"[^>]*checked""").containsMatchIn(formPage))
        assertContains(formPage, "Older, items not checked")
    }

    @Test
    fun `Save and add images saves, then opens the form at the image field (MCO-645)`() = testApplication {
        val author = createExtraUser()
        val client = app()
        val response = client.submitForm(
            url = "/designs/create",
            formParameters = form("name" to "Pictured farm", "category" to "FARM", "then" to "images"),
        ) { addAuthCookie(this, author); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        val redirect = response.headers["HX-Redirect"].orEmpty()
        val ideaId = Regex("""^/designs/(\d+)/edit\?then=images#design-images$""").find(redirect)?.groupValues?.get(1)?.toInt()
        assertNotNull(ideaId, "back to the form at the image field: $redirect")
        assertEquals("Pictured farm", idea(ideaId).name)

        // About it opens on arrival, and the image field is there to use.
        val form = client.get("/designs/$ideaId/edit?then=images") { addAuthCookie(this, author) }.bodyAsText()
        assertTrue(Regex("""<details class="idea-form__section" open[^>]*>\s*<summary[^>]*>\s*<h2[^>]*>About it""").containsMatchIn(form), "About it is open")
        assertContains(form, "Add an image")
    }

    @Test
    fun `a name and a category save a private design, and nothing is answered for its author`() = testApplication {
        val author = createExtraUser()
        val response = app().submitForm(
            url = "/designs/create",
            formParameters = form("name" to "Bamboo farm", "category" to "FARM"),
        ) { addAuthCookie(this, author); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        val ideaId = response.headers["HX-Redirect"]?.removePrefix("/designs/")?.toIntOrNull()
        assertNotNull(ideaId, "redirected to the new design: ${response.headers["HX-Redirect"]}")

        val idea = idea(ideaId)
        assertEquals("Bamboo farm", idea.name)
        assertEquals(IdeaVisibility.PRIVATE, idea.visibility)
        assertEquals(author.id, idea.createdBy)
        assertNull(idea.difficulty, "no difficulty (MCO-447)")
        assertNull(idea.author, "no credit, rather than the person saving")
        assertNull(idea.worksIn, "no range, rather than All versions")
    }

    @Test
    fun `a save without a name or category is refused in place, and nothing is created`() = testApplication {
        val author = createExtraUser()
        val response = app().submitForm(
            url = "/designs/create",
            formParameters = form("description" to "Nothing else yet"),
        ) { addAuthCookie(this, author); htmx() }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        val body = response.bodyAsText()
        assertContains(body, "hx-target=\"#idea-form\"")
        assertContains(body, "Couldn't save.")
        assertContains(body, "Nothing else yet", message = "the author's input stays in the form")
        assertEquals(0, designCount(author.id))
    }

    @Test
    fun `a refused save says why at the field, links to it, and names nothing internal (board F4)`() = testApplication {
        val author = createExtraUser()
        val response = app().submitForm(
            url = "/designs/create",
            formParameters = form("name" to "Ic"),
        ) { addAuthCookie(this, author); htmx() }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        val body = response.bodyAsText()
        // At the field, in words.
        assertContains(body, "At least 3 characters.")
        assertContains(body, "Pick a category.")
        // In the callout, linking to each field.
        assertContains(body, "<a href=\"#draft-name\">The name is too short.</a>")
        assertContains(body, "<a href=\"#draft-category\">The category is missing.</a>")
        listOf("FARM, STORAGE", "must be one of", "storageType", "minecraft:").forEach {
            assertFalse(body.contains(it), "the refusal shows \"$it\"")
        }
    }

    @Test
    fun `saving needs a signed-in user`() = testApplication {
        val response = app().submitForm(url = "/designs/create", formParameters = form("name" to "x", "category" to "FARM"))
        assertEquals(HttpStatusCode.Found, response.status)
    }

    @Test
    fun `the draft routes are gone`() = testApplication {
        val ideaId = design(user)
        val client = app()
        assertEquals(HttpStatusCode.NotFound, client.get("/designs/drafts/1/edit") { addAuthCookie(this) }.status)
        assertEquals(HttpStatusCode.NotFound, client.submitForm("/designs/$ideaId/revert", form()) { addAuthCookie(this) }.status)
        assertFalse(tableExists("idea_drafts"), "the migration drops the table")
    }

    // --- Editing in place ------------------------------------------------------------------------

    @Test
    fun `editing a shared design keeps it visible to others throughout`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val reader = createExtraUser()
        val ideaId = design(owner, complete = true, visibility = IdeaVisibility.PUBLIC)
        val client = app()

        // Opening the edit form changes nothing: the design is not reverted, hidden or copied.
        val editForm = client.get("/designs/$ideaId/edit") { addAuthCookie(this, owner) }
        assertEquals(HttpStatusCode.OK, editForm.status)
        assertContains(editForm.bodyAsText(), "value=\"Complete farm\"", message = "the form is filled from the design")
        assertEquals(HttpStatusCode.OK, client.get("/designs/$ideaId") { addAuthCookie(this, reader) }.status)

        val saved = client.submitForm(
            url = "/designs/$ideaId/edit",
            formParameters = completeForm("name" to "Complete farm, v2"),
        ) { addAuthCookie(this, owner); htmx() }
        assertEquals(HttpStatusCode.OK, saved.status)
        assertEquals("/designs/$ideaId", saved.headers["HX-Redirect"])

        val page = client.get("/designs/$ideaId") { addAuthCookie(this, reader) }
        assertEquals(HttpStatusCode.OK, page.status)
        assertContains(page.bodyAsText(), "Complete farm, v2")
        assertEquals(IdeaVisibility.PUBLIC, idea(ideaId).visibility, "a save does not change who can see it")
    }

    @Test
    fun `a shared design can't be saved without what sharing needs`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val ideaId = design(owner, complete = true, visibility = IdeaVisibility.PUBLIC)

        // The materials and the version range are taken out; the credit stays.
        val response = app().submitForm(
            url = "/designs/$ideaId/edit",
            formParameters = form("name" to "Gutted farm", "category" to "FARM", "credit" to "unknown"),
        ) { addAuthCookie(this, owner); htmx() }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        val body = response.bodyAsText()
        assertContains(body, "Needs: a material list, a version range")
        assertContains(body, "make it private first")
        assertEquals("Complete farm", idea(ideaId).name, "nothing was saved")
    }

    @Test
    fun `a design waiting for review can't be saved without what sharing needs (MCO-311)`() = testApplication {
        val owner = createExtraUser()
        val ideaId = design(owner, complete = true, visibility = IdeaVisibility.PENDING_REVIEW)

        val response = app().submitForm(
            url = "/designs/$ideaId/edit",
            formParameters = form("name" to "Gutted farm", "category" to "FARM", "credit" to "unknown"),
        ) { addAuthCookie(this, owner); htmx() }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(response.bodyAsText(), "withdraw it from review first")
        assertEquals("Complete farm", idea(ideaId).name, "nothing was saved")
    }

    @Test
    fun `made private again, it saves without them`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val ideaId = design(owner, complete = true, visibility = IdeaVisibility.PUBLIC)
        val client = app()

        val unshared = client.patch("/designs/$ideaId/private") { addAuthCookie(this, owner); htmx() }
        assertEquals(HttpStatusCode.OK, unshared.status)
        assertEquals(IdeaVisibility.PRIVATE, idea(ideaId).visibility)
        // Still complete, so the control offers Share again rather than a list of needs.
        assertContains(unshared.bodyAsText(), "hx-patch=\"/designs/$ideaId/public\"")

        val saved = client.submitForm(
            url = "/designs/$ideaId/edit",
            formParameters = form("name" to "Gutted farm", "category" to "FARM"),
        ) { addAuthCookie(this, owner); htmx() }
        assertEquals(HttpStatusCode.OK, saved.status)
        assertEquals("Gutted farm", idea(ideaId).name)
    }

    @Test
    fun `only the design's creator can edit it, or make it private`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val stranger = createExtraUser("idea_reviewer")
        val ideaId = design(owner, complete = true, visibility = IdeaVisibility.PUBLIC)
        val client = app()

        assertEquals(HttpStatusCode.Forbidden, client.get("/designs/$ideaId/edit") { addAuthCookie(this, stranger) }.status)
        assertEquals(
            HttpStatusCode.Forbidden,
            client.submitForm("/designs/$ideaId/edit", completeForm("name" to "Hijacked")) { addAuthCookie(this, stranger); htmx() }.status,
        )
        assertEquals(HttpStatusCode.Forbidden, client.patch("/designs/$ideaId/private") { addAuthCookie(this, stranger); htmx() }.status)
        assertEquals("Complete farm", idea(ideaId).name)
        assertEquals(IdeaVisibility.PUBLIC, idea(ideaId).visibility)
    }

    @Test
    fun `a superadmin may edit someone else's design`() = testApplication {
        val owner = createExtraUser()
        val admin = createExtraUser("superadmin")
        val ideaId = design(owner)

        assertEquals(HttpStatusCode.OK, app().get("/designs/$ideaId/edit") { addAuthCookie(this, admin) }.status)
    }

    @Test
    fun `editing a design keeps what it produces (MCO-412)`() = runBlocking {
        // Saving the form replaces the design's modes wholesale, so the edit form has to carry every
        // mode, rate and build-time list back — an unmeasured rate as null, not 0.
        val ideaId = design(
            user,
            modes = listOf(
                DesignFormProductionMode("Max speed", mapOf("minecraft:ice" to 71000)),
                DesignFormProductionMode("Slowed", mapOf("minecraft:ice" to 18000, "minecraft:packed_ice" to null)),
                DesignFormProductionMode("4 modules", kind = IdeaModeKind.BUILD_TIME, requirements = mapOf("minecraft:cobblestone" to 1600)),
            ),
        )

        val data = (GetDesignFormDataStep.process(ideaId) as Result.Success).value
        assertNotNull(data)
        val modes = data.productionModes.orEmpty()
        assertEquals(listOf("Max speed", "Slowed", "4 modules"), modes.map { it.name })
        assertEquals(mapOf("minecraft:ice" to 18000, "minecraft:packed_ice" to null), modes[1].rates)
        assertEquals(mapOf("minecraft:cobblestone" to 1600), modes[2].requirements)

        // And back again: writing what was read leaves the design as it was.
        assertTrue(app.mcorg.pipeline.idea.form.UpdateDesignStep.process(
            app.mcorg.pipeline.idea.form.UpdateDesignInput(ideaId, data.toCreateInput())
        ) is Result.Success)
        val stored = GetIdeaProductionModesStep(ideaId).process(Unit).getOrNull()
        assertNotNull(stored)
        assertEquals(listOf("Max speed", "Slowed", "4 modules"), stored.map { it.name })
        assertEquals(mapOf("minecraft:ice" to 18000, "minecraft:packed_ice" to null), stored[1].rates)
    }

    @Test
    fun `editing a design keeps what each mode uses, an unmeasured use as null (MCO-452)`() = runBlocking {
        val ideaId = design(
            user,
            modes = listOf(
                DesignFormProductionMode("Oak", mapOf("minecraft:oak_log" to 48000), uses = mapOf("minecraft:bone_meal" to null)),
                DesignFormProductionMode("Birch", mapOf("minecraft:birch_log" to 57700), uses = mapOf("minecraft:bone_meal" to 1800)),
                // Says what it uses and nothing it makes: still a mode worth keeping.
                DesignFormProductionMode("Idle", uses = mapOf("minecraft:bone_meal" to 10)),
            ),
        )

        val stored = GetIdeaProductionModesStep(ideaId).process(Unit).getOrNull()
        assertNotNull(stored)
        assertEquals(listOf("Oak", "Birch", "Idle"), stored.map { it.name })
        assertEquals(mapOf("minecraft:bone_meal" to null), stored[0].uses)
        assertEquals(mapOf("minecraft:bone_meal" to 1800), stored[1].uses)
        assertEquals(emptyMap(), stored[2].rates)

        val data = (GetDesignFormDataStep.process(ideaId) as Result.Success).value
        assertNotNull(data)
        assertEquals(mapOf("minecraft:bone_meal" to null), data.productionModes.orEmpty()[0].uses)

        // Writing what was read leaves the uses as they were: the save replaces modes wholesale.
        assertTrue(app.mcorg.pipeline.idea.form.UpdateDesignStep.process(
            app.mcorg.pipeline.idea.form.UpdateDesignInput(ideaId, data.toCreateInput())
        ) is Result.Success)
        val again = GetIdeaProductionModesStep(ideaId).process(Unit).getOrNull()
        assertEquals(stored.map { it.name to it.uses }, again?.map { it.name to it.uses })
    }

    @Test
    fun `a design that produces nothing reads back with no modes`() = runBlocking {
        val data = (GetDesignFormDataStep.process(design(user)) as Result.Success).value
        assertNotNull(data)
        assertNull(data.productionModes, "most builds produce nothing")
    }

    // --- Sharing ---------------------------------------------------------------------------------

    @Test
    fun `Share is not offered until the list is met, and the page says what is missing`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val ideaId = design(owner)

        val body = app().get("/designs/$ideaId") { addAuthCookie(this, owner) }.bodyAsText()

        assertContains(body, "Before it can be shared, it needs a material list, a version range, who made it and a link to where it came from.")
        assertFalse(body.contains("hx-patch=\"/designs/$ideaId/public\""), "no Share button that would refuse")
    }

    @Test
    fun `Share is offered once the list is met, with no difficulty or description`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val ideaId = design(owner, complete = true)
        val client = app()

        val page = client.get("/designs/$ideaId") { addAuthCookie(this, owner) }.bodyAsText()
        assertContains(page, "hx-patch=\"/designs/$ideaId/public\"")
        assertFalse(page.contains("Before it can be shared"))
        // Share swaps only the control, so the page states privacy there and nowhere else: a
        // "Private" badge beside it stayed after sharing (MCO-640 UX review).
        assertFalse(page.contains("badge--status"), "no second privacy state outside the control")

        val shared = client.patch("/designs/$ideaId/public") { addAuthCookie(this, owner); htmx() }
        assertEquals(HttpStatusCode.OK, shared.status)
        assertContains(shared.bodyAsText(), "Shared with the community")
        val idea = idea(ideaId)
        assertEquals(IdeaVisibility.PUBLIC, idea.visibility)
        assertNull(idea.difficulty, "a design shares without a difficulty (MCO-447)")
    }

    @Test
    fun `sharing a design that lacks the list is refused with what is missing`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val ideaId = design(owner, versionRange = MinecraftVersionRange.Unbounded)

        val response = app().patch("/designs/$ideaId/public") { addAuthCookie(this, owner); htmx() }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(response.bodyAsText(), "Before it can be shared, it needs a material list, who made it and a link to where it came from.")
        assertEquals(IdeaVisibility.PRIVATE, idea(ideaId).visibility)
    }

    /** MCO-454: overlapping ranges, and a with-changes range without its note, save but do not share. */
    @Test
    fun `sharing is refused for overlapping ranges, and for changes nobody described`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val ideaId = design(owner, complete = true)
        setVersions(
            ideaId,
            DesignVersions.Some(
                listOf(
                    VersionSpan(MinecraftVersion.Release(1, 17, 0), MinecraftVersion.Release(1, 21, 4)),
                    VersionSpan(MinecraftVersion.Release(1, 21, 3), null, withChanges = true),
                ),
            ),
        )

        val response = app().patch("/designs/$ideaId/public") { addAuthCookie(this, owner); htmx() }

        assertEquals(HttpStatusCode.UnprocessableEntity, response.status)
        assertContains(
            response.bodyAsText(),
            "Before it can be shared, it needs version ranges that don't overlap and a note on what changes between versions.",
        )
        assertEquals(IdeaVisibility.PRIVATE, idea(ideaId).visibility)
    }

    @Test
    fun `All versions counts as a chosen range, and unknown as an answer to Who made it`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val ideaId = design(
            owner,
            versionRange = MinecraftVersionRange.Unbounded,
            author = Author.Unknown,
            materials = mapOf("minecraft:stone" to 64),
            source = SOURCE,
        )

        val response = app().patch("/designs/$ideaId/public") { addAuthCookie(this, owner); htmx() }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(IdeaVisibility.PUBLIC, idea(ideaId).visibility)
    }

    @Test
    fun `a build-time variant's own material list counts as materials (MCO-463)`() = testApplication {
        val owner = createExtraUser("idea_reviewer")
        val ideaId = design(
            owner,
            versionRange = MinecraftVersionRange.Unbounded,
            author = Author.Unknown,
            modes = listOf(
                DesignFormProductionMode("4 modules", kind = IdeaModeKind.BUILD_TIME, requirements = mapOf("minecraft:cobblestone" to 1600)),
            ),
            source = SOURCE,
        )

        assertEquals(HttpStatusCode.OK, app().patch("/designs/$ideaId/public") { addAuthCookie(this, owner); htmx() }.status)
    }

    // --- Helpers ---------------------------------------------------------------------------------

    private fun setVersions(ideaId: Int, versions: DesignVersions) = runBlocking {
        DatabaseSteps.update<Int>(
            sql = SafeSQL.update("UPDATE ideas SET minecraft_version_range = ?::jsonb WHERE id = ?"),
            parameterSetter = { stmt, id ->
                stmt.setString(1, DesignVersionsJson.encode(versions))
                stmt.setInt(2, id)
            }
        ).process(ideaId)
    }

    private companion object {
        const val SOURCE = "https://discord.com/channels/1/2/3"
    }

    private fun design(
        owner: TokenProfile,
        complete: Boolean = false,
        visibility: IdeaVisibility = IdeaVisibility.PRIVATE,
        versionRange: MinecraftVersionRange? = if (complete) MinecraftVersionRange.Unbounded else null,
        author: Author? = if (complete) Author.SingleAuthor("Mossbottom") else null,
        materials: Map<String, Int>? = if (complete) mapOf("minecraft:stone" to 64) else null,
        modes: List<DesignFormProductionMode>? = null,
        /** Where it came from (MCO-455): sharing needs it, since none of these is credited "I did". */
        source: String? = if (complete) SOURCE else null,
    ): Int = runBlocking {
        val data = DesignFormData(
            name = if (complete) "Complete farm" else "Bare farm",
            category = IdeaCategory.FARM,
            author = author,
            versions = versionRange?.let(DesignVersions::fromRange),
            itemRequirements = materials,
            productionModes = modes,
        )
        val ideaId = when (val created = CreateIdeaStep(owner.id).process(data.toCreateInput())) {
            is Result.Failure -> fail("could not seed the design: ${created.error}")
            is Result.Success -> created.value
        }
        if (source != null) {
            DatabaseSteps.update<Int>(
                sql = SafeSQL.update("UPDATE ideas SET source_url = ? WHERE id = ?"),
                parameterSetter = { stmt, id -> stmt.setString(1, source); stmt.setInt(2, id) },
            ).process(ideaId)
        }
        if (visibility != IdeaVisibility.PRIVATE) {
            DatabaseSteps.update<Int>(
                sql = SafeSQL.update("UPDATE ideas SET visibility = ? WHERE id = ?"),
                parameterSetter = { stmt, id -> stmt.setString(1, visibility.name); stmt.setInt(2, id) },
            ).process(ideaId)
        }
        CacheManager.onIdeaCreated(ideaId)
        ideaId
    }

    /** The form a complete design posts: a material, All versions and a named author. */
    private fun completeForm(vararg overrides: Pair<String, String>): Parameters {
        val fields = linkedMapOf(
            "name" to "Complete farm",
            "category" to "FARM",
            "worksIn" to "all",
            "credit" to "other",
            "creditNames" to "Mossbottom",
            "itemRequirements[minecraft:stone]" to "64",
            "source" to SOURCE,
        )
        overrides.forEach { (k, v) -> fields[k] = v }
        return form(*fields.toList().toTypedArray())
    }

    private fun form(vararg pairs: Pair<String, String>): Parameters =
        ParametersBuilder().apply { pairs.forEach { (k, v) -> append(k, v) } }.build()

    private fun idea(ideaId: Int) = runBlocking {
        when (val result = GetIdeaStep.process(ideaId)) {
            is Result.Failure -> fail("could not read design $ideaId: ${result.error}")
            is Result.Success -> result.value
        }
    }

    private fun designCount(createdBy: Int): Int = runBlocking {
        (DatabaseSteps.query<Int, Int>(
            sql = SafeSQL.select("SELECT COUNT(*) FROM ideas WHERE created_by = ?"),
            parameterSetter = { stmt, id -> stmt.setInt(1, id) },
            resultMapper = { rs -> rs.next(); rs.getInt(1) },
        ).process(createdBy) as Result.Success).value
    }

    private fun tableExists(name: String): Boolean = runBlocking {
        (DatabaseSteps.query<String, Boolean>(
            sql = SafeSQL.select("SELECT to_regclass(?) IS NOT NULL"),
            parameterSetter = { stmt, table -> stmt.setString(1, table) },
            resultMapper = { rs -> rs.next(); rs.getBoolean(1) },
        ).process(name) as Result.Success).value
    }

    private fun HttpRequestBuilder.htmx() = header("HX-Request", "true")

    private fun ApplicationTestBuilder.app(): HttpClient = run {
        application {
            configureStatusStaticRouter()
            configureAppRouter()
        }
        createClient { followRedirects = false }
    }
}
