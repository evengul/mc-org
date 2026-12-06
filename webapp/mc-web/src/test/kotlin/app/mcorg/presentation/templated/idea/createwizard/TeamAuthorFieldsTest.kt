package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.Author
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertFalse

/**
 * MCO-624 — the team credit on the draft form. "+ Add Team Member" called a function that did not
 * exist, and every saved team came back with a blank, `required` row on the end, which the browser
 * would not let the form submit past.
 */
class TeamAuthorFieldsTest {

    private fun render(team: Author.Team?) = createHTML().div { teamAuthorFields(team) }

    @Test
    fun `a saved team shows its members and no blank row after them`() {
        val html = render(Author.Team(listOf(Author.TeamAuthor("Even", 0, "Lead", emptyList()))))

        assertContains(html, "name=\"teamMembers[0][name]\"")
        assertContains(html, "value=\"Even\"")
        assertFalse(html.contains("teamMembers[1]"), "no trailing blank row; was: $html")
    }

    @Test
    fun `no member name is required by the browser`() {
        assertFalse(render(null).contains("required"), "the server asks for a member; the browser must not block the form")
    }

    @Test
    fun `the add button asks for the row after the last member`() {
        val html = render(
            Author.Team(
                listOf(
                    Author.TeamAuthor("Even", 0, "Lead", emptyList()),
                    Author.TeamAuthor("Ola", 1, "Builder", emptyList()),
                )
            )
        )

        assertContains(html, "hx-get=\"/designs/create/team-member-field?index=2\"")
        assertFalse(html.contains("addTeamMember()"))
    }

    @Test
    fun `a new team starts with one blank row and asks for the second`() {
        val html = render(null)

        assertContains(html, "name=\"teamMembers[0][name]\"")
        assertContains(html, "hx-get=\"/designs/create/team-member-field?index=1\"")
    }
}
