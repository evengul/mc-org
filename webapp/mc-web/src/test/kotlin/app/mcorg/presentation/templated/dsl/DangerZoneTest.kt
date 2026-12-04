package app.mcorg.presentation.templated.dsl

import kotlinx.html.div
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** MCO-730: a plain last section, headed by its verb, with one sentence that has the numbers. */
class DangerZoneTest {

    @Test
    fun `the danger zone is a heading, one sentence and the button, with no box or glyph`() {
        val html = createHTML().div {
            dangerZone(title = "Delete world", sentence = "Its 3 projects go.") { dangerButton { +"Delete world" } }
        }
        assertContains(html, "danger-zone__title")
        assertContains(html, ">Delete world<")
        assertContains(html, "Its 3 projects go.")
        assertContains(html, "btn--danger")
        assertFalse(html.contains("Danger Zone"))
        assertFalse(html.contains("\u26A0"))
    }

    @Test
    fun `the stylesheet draws no glyph, fill or red border`() {
        val css = DangerZoneTest::class.java.getResource("/static/styles/components/danger-zone.css")!!.readText()
        assertFalse(css.contains("26A0"))
        assertFalse(css.contains("--red"))
        assertFalse(css.contains("content:"))
        assertFalse(css.contains("background"))
    }

    @Test
    fun `a world sentence says the project count and who it goes for`() {
        assertEquals(
            "Its 30 projects and their tasks and resources go with it, for both members.",
            worldDeletionSentence(projects = 30, members = 2),
        )
        assertEquals(
            "Its 30 projects and their tasks and resources go with it, for you.",
            worldDeletionSentence(projects = 30, members = 1),
        )
        assertEquals(
            "Its 30 projects and their tasks and resources go with it, for all 4 members.",
            worldDeletionSentence(projects = 30, members = 4),
        )
        assertEquals(
            "Its 1 project and its tasks and resources go with it, for you.",
            worldDeletionSentence(projects = 1, members = 1),
        )
        assertEquals(
            "It has no projects, so only the world itself goes, for you.",
            worldDeletionSentence(projects = 0, members = 1),
        )
    }

    @Test
    fun `a project sentence leaves out a count that is zero`() {
        assertEquals(
            "Its 35 resources, 8 tasks and the progress on them go with it.",
            projectDeletionSentence(resources = 35, tasks = 8, outputs = 2),
        )
        assertEquals(
            "Its 35 resources and the progress on them go with it.",
            projectDeletionSentence(resources = 35, tasks = 0, outputs = 0),
        )
        assertEquals(
            "Its 8 tasks and the progress on them go with it.",
            projectDeletionSentence(resources = 0, tasks = 8, outputs = 0),
        )
        assertEquals(
            "Its 1 resource and the progress on them go with it.",
            projectDeletionSentence(resources = 1, tasks = 0, outputs = 0),
        )
    }

    @Test
    fun `a farm with no resources or tasks says its outputs leave the roadmap`() {
        assertEquals("Its 8 outputs leave the roadmap with it.", projectDeletionSentence(0, 0, 8))
        assertEquals("Its 1 output leaves the roadmap with it.", projectDeletionSentence(0, 0, 1))
        assertEquals("Nothing else goes with it.", projectDeletionSentence(0, 0, 0))
    }

    @Test
    fun `an account sentence says which worlds stay and which go`() {
        assertEquals(
            "Your designs and comments go with it. Your 3 worlds stay with their other members.",
            accountDeletionSentence(List(3) { AccountWorld("W$it", hasOtherMembers = true) }),
        )
        assertEquals(
            "Your designs and comments go with it. Your 1 world stays with its other members.",
            accountDeletionSentence(listOf(AccountWorld("A", true))),
        )
        assertEquals(
            "Your designs and comments go with it. Your world Forever goes with it, as you are its only member.",
            accountDeletionSentence(listOf(AccountWorld("Forever", false))),
        )
        assertEquals(
            "Your designs and comments go with it. Your 1 world stays with its other members. " +
                "Your worlds Alpha and Beta go with it, as you are the only member of each.",
            accountDeletionSentence(
                listOf(AccountWorld("Alpha", false), AccountWorld("K", true), AccountWorld("Beta", false))
            ),
        )
        assertEquals("Your designs and comments go with it.", accountDeletionSentence(emptyList()))
    }
}
