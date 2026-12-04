package app.mcorg.presentation.templated.dsl.pages

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.world.World
import app.mcorg.test.fixtures.TestDataFactory
import org.junit.jupiter.api.Test
import java.time.ZonedDateTime
import kotlin.test.assertContains
import kotlin.test.assertFalse

/** MCO-733: the Worlds page says things in words and draws no icons. */
class WorldListPageTest {

    private val user = TestDataFactory.createTestTokenProfile()
    private val versions = listOf(MinecraftVersion.fromString("1.21.4") as MinecraftVersion.Release)

    private fun world(id: Int, name: String, pinned: Boolean = false) = World(
        id = id,
        name = name,
        description = "",
        version = MinecraftVersion.fromString("1.21.4"),
        completedProjects = 0,
        totalProjects = 0,
        createdAt = ZonedDateTime.now(),
        updatedAt = ZonedDateTime.now(),
        pinned = pinned,
    )

    private fun page(worlds: List<World>) = worldListPage(user, worlds, versions)

    @Test
    fun `a page with worlds draws no svg and no arrows`() {
        val html = page(listOf(world(1, "Alpha", pinned = true), world(2, "Beta"), world(3, "Gamma")))

        // The breadcrumb's chevron is the only svg the app draws, and this page has no breadcrumb.
        assertFalse(html.contains("<svg class=\"icon"), "an icon is still drawn")
        assertFalse(html.contains("→"))
        assertContains(html, ">Open world<")
        assertContains(html, ">+ New project<")
    }

    @Test
    fun `pinning is a word that follows the state`() {
        val html = page(listOf(world(1, "Alpha", pinned = true), world(2, "Beta", pinned = false)))

        assertContains(html, "aria-pressed=\"true\"")
        assertContains(html, ">Pinned<")
        assertContains(html, "aria-pressed=\"false\"")
        assertContains(html, ">Pin<")
        assertContains(html, "hx-target=\"#worlds-content\"")
    }

    @Test
    fun `the version is muted text, not a pill, and the roster name is the link`() {
        val html = page(listOf(world(1, "Alpha"), world(2, "Beta")))

        assertFalse(html.contains("badge--neutral"))
        assertContains(html, "class=\"world-version\"")
        assertContains(html, "<a href=\"/worlds/2/roadmap\" class=\"world-name world-row__name\">Beta</a>")
    }

    @Test
    fun `the empty state is a heading, a sentence, one action and a note, with no feature list`() {
        val html = page(emptyList())

        assertContains(html, "No worlds yet")
        assertContains(html, "<h1 class=\"page-heading__title\">No worlds yet</h1>")
        assertContains(html, ">+ Create world<")
        assertContains(html, "An invitation to a world shows up here once it is sent.")
        assertFalse(html.contains("worlds-feature"))
        assertFalse(html.contains("empty-state__glyph"))
        assertFalse(html.contains("<svg class=\"icon"))
    }

    @Test
    fun `the version in the create dialog is a native select`() {
        val html = page(emptyList())

        assertContains(html, "<select class=\"form-control\" id=\"create-world-version\" name=\"version\">")
        assertContains(html, "<option value=\"1.21.4\" selected=\"selected\">1.21.4</option>")
        assertFalse(html.contains("data-version-select"))
    }
}
