package app.mcorg.presentation.templated.dsl

import kotlinx.html.div
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertEquals

class NavigationTest {

    private fun render(block: kotlinx.html.FlowContent.() -> Unit): String {
        return createHTML().div { block() }
    }

    @Test
    fun `appHeader emits header with app-header class`() {
        val html = render { appHeader() }
        assertTrue(html.contains("<header"))
        assertTrue(html.contains("app-header"))
    }

    @Test
    fun `appHeader renders desktop and mobile sections`() {
        val html = render { appHeader(worldName = "Survival") }
        assertTrue(html.contains("app-header__desktop"))
        assertTrue(html.contains("app-header__mobile"))
    }

    @Test
    fun `appHeader renders logo`() {
        val html = render { appHeader() }
        assertTrue(html.contains("app-header__logo"))
        assertTrue(html.contains("Seam"))
    }

    @Test
    fun `appHeader renders breadcrumb with single segment`() {
        val html = render {
            appHeader {
                breadcrumb("Worlds", "/worlds")
            }
        }
        assertTrue(html.contains("breadcrumb"))
        assertTrue(html.contains("Worlds"))
        assertTrue(html.contains("/worlds"))
    }

    @Test
    fun `appHeader renders breadcrumb with chained segments and current`() {
        val html = render {
            appHeader(worldName = "Survival") {
                breadcrumb("Worlds", "/worlds")
                    .link("Survival", "/worlds/1/projects")
                    .current("Iron Farm")
            }
        }
        assertTrue(html.contains("Worlds"))
        assertTrue(html.contains("Survival"))
        assertTrue(html.contains("Iron Farm"))
        assertTrue(html.contains("breadcrumb__item--current"))
        // Separators between segments
        val sepCount = Regex("breadcrumb__sep").findAll(html).count()
        assertEquals(2, sepCount)
    }

    @Test
    fun `the breadcrumb separator is a 16 px chevron, hidden from screen readers`() {
        val html = render { appHeader { link("Worlds", "/worlds").current("Survival") } }
        val sep = html.substringAfter("<span class=\"breadcrumb__sep\"").substringBefore("</span>")
        assertContains(sep, "aria-hidden=\"true\"")
        assertContains(sep, "width=\"16px\"")
        assertContains(sep, "m9 18 6-6-6-6")
        assertFalse(html.contains("›"))
    }

    @Test
    fun `appHeader renders Designs link`() {
        val html = render { appHeader(user = app.mcorg.test.fixtures.TestDataFactory.createTestTokenProfile()) }
        assertTrue(html.contains("app-header__actions"))
        assertTrue(html.contains(">Designs<"))
        assertFalse(html.contains("Ideas"))
        assertTrue(html.contains("/designs"))
    }

    @Test
    fun `appHeader renders Profile link when user is signed in`() {
        val user = app.mcorg.test.fixtures.TestDataFactory.createTestTokenProfile()
        val html = render { appHeader(user = user) }
        assertTrue(html.contains("Profile"))
        assertTrue(html.contains("/profile"))
    }

    @Test
    fun `appHeader does not render Profile link when user is null`() {
        val html = render { appHeader(user = null) }
        // The string "Profile" would only appear from the explicit link; not rendered without user
        assertTrue(!html.contains(">Profile<"))
    }

    @Test
    fun `mobile header shows world name`() {
        val html = render { appHeader(worldName = "Creative", worldId = 2) }
        assertTrue(html.contains("app-header__world-name"))
        assertTrue(html.contains("Creative"))
    }

    @Test
    fun `mobile header outside a world has the mark on the left and no world name`() {
        val html = render { appHeader(user = app.mcorg.test.fixtures.TestDataFactory.createTestTokenProfile()) }
        val mobile = html.substring(html.indexOf("app-header__mobile"), html.indexOf("<dialog"))
        assertTrue(mobile.contains("app-header__mark"))
        assertTrue(mobile.contains("href=\"/\""))
        assertFalse(mobile.contains("app-header__world-name"))
        assertTrue(mobile.contains("app-header__menu"))
    }

    /** Mobile round: outside a world the bar's centre was empty while the page spent a line on its h1. */
    @Test
    fun `mobile header outside a world names the page in the centre, hidden from screen readers`() {
        val html = render { appHeader(user = app.mcorg.test.fixtures.TestDataFactory.createTestTokenProfile(), pageName = "Worlds") }
        val mobile = html.substring(html.indexOf("app-header__mobile"), html.indexOf("<dialog"))
        assertContains(mobile, """<span class="app-header__world-name" aria-hidden="true">Worlds</span>""")
    }

    @Test
    fun `inside a world the centre is the world, whatever the page's name`() {
        val html = render { appHeader(worldName = "Creative", worldId = 7, pageName = "Settings") }
        val mobile = html.substring(html.indexOf("app-header__mobile"))
        assertContains(mobile, "Creative")
        assertFalse(mobile.contains(">Settings<"))
    }

    @Test
    fun `a heading whose title is in the header keeps its h1 and says so in a class`() {
        val html = render { pageHeading("Worlds", "1 world", titleInHeader = true) }
        assertContains(html, "page-heading page-heading--title-in-header")
        assertContains(html, """<h1 class="page-heading__title">Worlds</h1>""")
        assertContains(html, "1 world")
    }

    @Test
    fun `mobile header on a page with a parent shows the back arrow instead of the mark`() {
        val html = render { appHeader(back = HeaderBack("/designs", "Designs")) }
        val mobile = html.substring(html.indexOf("app-header__mobile"))
        assertTrue(mobile.contains("app-header__back"))
        assertTrue(mobile.contains("href=\"/designs\""))
        assertTrue(mobile.contains("Back to Designs"))
        assertFalse(mobile.contains("app-header__mark"))
    }

    @Test
    fun `mobile header inside a world links the world name to the roadmap`() {
        val html = render { appHeader(worldName = "Creative", worldId = 7) }
        assertTrue(html.contains("href=\"/worlds/7/roadmap\""))
    }

    @Test
    fun `drawer shows the player and the signed-in links, last Sign out`() {
        val user = app.mcorg.test.fixtures.TestDataFactory.createTestTokenProfile()
        val html = render { appHeader(user = user, worldCount = 3) }
        val drawer = html.substring(html.indexOf("<dialog"))
        assertTrue(drawer.contains(user.minecraftUsername))
        assertTrue(drawer.contains("href=\"/worlds\""))
        assertTrue(drawer.contains("nav-drawer__count\">3<"))
        assertTrue(drawer.contains("href=\"/profile\""))
        assertFalse(drawer.contains("Admin"))
        assertFalse(drawer.contains("Roadmap"))
        assertTrue(drawer.indexOf("Sign out") > drawer.indexOf("Profile"))
        assertTrue(drawer.contains("/auth/sign-out"))
    }

    @Test
    fun `drawer shows Admin to superadmins only`() {
        val admin = app.mcorg.test.fixtures.TestDataFactory.createTestTokenProfile(roles = listOf("superadmin"))
        assertTrue(render { appHeader(user = admin) }.contains("href=\"/admin\""))
        val member = app.mcorg.test.fixtures.TestDataFactory.createTestTokenProfile()
        assertFalse(render { appHeader(user = member) }.substringAfter("<dialog").contains("/admin"))
    }

    @Test
    fun `drawer world group lists World settings for admins and Project settings on a project page`() {
        val user = app.mcorg.test.fixtures.TestDataFactory.createTestTokenProfile()
        val member = render { appHeader(worldName = "W", worldId = 4, user = user) }.substringAfter("<dialog")
        assertTrue(member.contains("href=\"/worlds/4/roadmap\""))
        assertFalse(member.contains("World settings"))
        assertFalse(member.contains("Project settings"))

        val admin = render {
            appHeader(
                worldName = "W", worldId = 4, user = user, isWorldAdmin = true,
                projectSettingsHref = "/worlds/4/projects/9/settings",
            )
        }.substringAfter("<dialog")
        assertTrue(admin.contains("href=\"/worlds/4/settings\""))
        assertTrue(admin.contains("href=\"/worlds/4/projects/9/settings\""))
    }

    @Test
    fun `drawer is a dialog the script can open`() {
        val html = render { appHeader(user = app.mcorg.test.fixtures.TestDataFactory.createTestTokenProfile()) }
        assertTrue(html.contains("<dialog class=\"nav-drawer\" id=\"$NAV_DRAWER_ID\""))
        assertTrue(html.contains("data-nav-drawer-open=\"$NAV_DRAWER_ID\""))
    }

    /**
     * Settings moved out of the app header (MCO-540): a bare gear at the far end of the bar was
     * too small and too far from the page it configured. World settings is a world tab now, and
     * project settings a button in the project's own header.
     */
    @Test
    fun `the app header carries no settings link`() {
        val html = render { appHeader(worldId = 42) }
        assertTrue(!html.contains("/worlds/42/settings"))
        assertTrue(!html.contains("⚙"))
    }

    @Test
    fun `no breadcrumb nav rendered when breadcrumbBlock is null`() {
        val html = render { appHeader() }
        assertTrue(!html.contains("<nav class=\"breadcrumb\""))
    }

    @Test
    fun `signed out the header is the mark alone, with no links, menu button or drawer`() {
        val html = render { appHeader(user = null) }
        assertTrue(html.contains("app-header__logo"))
        assertTrue(html.contains("app-header__mark"))
        assertFalse(html.contains("app-header__actions"))
        assertFalse(html.contains("app-header__menu"))
        assertFalse(html.contains("<dialog"))
        assertFalse(html.contains("/profile"))
    }
}
