package app.mcorg.presentation.templated.idea

import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.Author
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.parseDesignForm
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.idea.validators.ValidateIdeaAuthorStep
import app.mcorg.pipeline.idea.validators.parseCredit
import app.mcorg.presentation.templated.idea.createwizard.creditFields
import app.mcorg.presentation.templated.idea.createwizard.versionsAndCreditSummary
import io.ktor.http.Parameters
import kotlinx.coroutines.runBlocking
import kotlinx.html.div
import kotlinx.html.stream.createHTML
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** MCO-453: an unknown author is a state, and a blank credit is never filled in with the saver. */
class AuthorCreditTest {

    // --- Storage ---------------------------------------------------------------------------------

    @Test
    fun `existing author rows read unchanged`() {
        val single = Json.decodeFromString(
            Author.serializer(),
            """{"name": "Booty", "type": "app.mcorg.domain.model.idea.Author.SingleAuthor"}"""
        )
        val team = Json.decodeFromString(
            Author.serializer(),
            """{"type": "app.mcorg.domain.model.idea.Author.Team", "members": [
                {"name": "A", "order": 0, "role": "Lead", "contributions": ["Design"]},
                {"name": "B", "order": 1, "role": "", "contributions": []}]}"""
        )

        assertEquals(Author.SingleAuthor("Booty"), single)
        assertEquals(listOf("A", "B"), team.creditNames)
    }

    @Test
    fun `unknown is stored as its own type with no name - the shape V2_93_0 writes`() {
        val stored = Json.encodeToString(Author.serializer(), Author.Unknown)

        assertEquals("""{"type":"app.mcorg.domain.model.idea.Author.Unknown"}""", stored)
        assertEquals(Author.Unknown, Json.decodeFromString(Author.serializer(), stored))
    }

    // --- How it reads ----------------------------------------------------------------------------

    @Test
    fun `unknown never follows by`() {
        assertEquals("author unknown", Author.Unknown.creditPhrase())
        assertEquals("Author unknown", Author.Unknown.creditAtLineStart())
        assertEquals("by Mossbottom", Author.SingleAuthor("Mossbottom").creditPhrase())
        assertEquals(
            "by A, B",
            Author.Team(listOf(Author.TeamAuthor("B", 1, "", emptyList()), Author.TeamAuthor("A", 0, "", emptyList())))
                .creditAtLineStart()
        )
    }

    // --- Who made it -----------------------------------------------------------------------------

    @Test
    fun `each answer becomes its credit`() {
        assertEquals(Author.SingleAuthor("Pebblewick"), parseCredit(params("credit" to "self"), "Pebblewick"))
        assertEquals(Author.Unknown, parseCredit(params("credit" to "unknown", "creditNames" to "Mossbottom"), "Pebblewick"))
        assertEquals(Author.SingleAuthor("Mossbottom"), parseCredit(params("credit" to "other", "creditNames" to " Mossbottom "), "Pebblewick"))

        val team = parseCredit(
            Parameters.build {
                append("credit", "other")
                appendAll("creditNames", listOf("Mossbottom", "", "Booty"))
            },
            "Pebblewick",
        )
        assertIs<Author.Team>(team)
        assertEquals(listOf("Mossbottom", "Booty"), team.creditNames)
    }

    @Test
    fun `I did with someone else is a team with you first`() {
        val credit = parseCredit(
            Parameters.build {
                append("credit", "self")
                appendAll("creditWithNames", listOf(" Mossbottom ", ""))
                // "Someone else"'s hidden field still posts; under "I did" it is not read.
                append("creditNames", "Booty")
            },
            "Pebblewick",
        )

        assertIs<Author.Team>(credit)
        assertEquals(listOf("Pebblewick", "Mossbottom"), credit.creditNames)
        assertEquals(Author.SingleAuthor("Pebblewick"), parseCredit(params("credit" to "self", "creditWithNames" to " "), "Pebblewick"))
    }

    @Test
    fun `no answer is no credit, never the person saving`() {
        assertNull(parseCredit(Parameters.Empty, "Pebblewick"))
        assertNull(parseCredit(params("creditNames" to ""), "Pebblewick"))
        assertNull(parseCredit(params("credit" to "other", "creditNames" to "  "), "Pebblewick"))

        assertNull(parseDesignForm(params("name" to "x"), "Pebblewick").author)
    }

    @Test
    fun `saving needs no answer, but refuses half of one (MCO-640)`() = runBlocking {
        val none = ValidateIdeaAuthorStep("Pebblewick").process(Parameters.Empty)
        val noName = ValidateIdeaAuthorStep("Pebblewick").process(params("credit" to "other"))
        val unknown = ValidateIdeaAuthorStep("Pebblewick").process(params("credit" to "unknown"))

        assertNull((none as Result.Success).value, "a private design may be saved without credit")
        assertEquals("creditNames", ((noName as Result.Failure).error as ValidationFailure.CustomValidation).parameterName)
        assertEquals(Author.Unknown, (unknown as Result.Success).value)
    }

    // --- The form --------------------------------------------------------------------------------

    @Test
    fun `a new design has no answer picked`() {
        val html = render(null)

        assertContains(html, "Who made it")
        assertContains(html, "Credited to Pebblewick")
        assertEquals(3, Regex("""type="radio"""").findAll(html).count())
        assertFalse(html.contains("checked"), "nothing picked on a new design; was: $html")
    }

    @Test
    fun `a stored credit picks its answer`() {
        assertTrue(checkedValue(render(Author.SingleAuthor("Pebblewick"))) == "self")
        assertTrue(checkedValue(render(Author.Unknown)) == "unknown")

        val other = render(Author.SingleAuthor("Mossbottom"))
        assertEquals("other", checkedValue(other))
        assertContains(other, """value="Mossbottom"""")
    }

    @Test
    fun `a team that starts with you opens under I did, with the others filled in`() {
        val yours = render(team("Pebblewick", "Mossbottom"))
        assertEquals("self", checkedValue(yours))
        assertContains(yours, "Credited to Pebblewick, Mossbottom")
        assertContains(yours, """name="creditWithNames" value="Mossbottom"""")
        assertFalse(yours.contains("""name="creditWithNames" value="Pebblewick""""), "you are not a field of your own")

        val theirs = render(team("Mossbottom", "Pebblewick"))
        assertEquals("other", checkedValue(theirs))
        assertContains(theirs, "Credited to Pebblewick<")
    }

    @Test
    fun `the section summary says author unknown, and says when a credit is not set`() {
        val unknown = DesignFormData(
            author = Author.Unknown,
            versions = DesignVersions.fromRange(MinecraftVersionRange.LowerBounded(MinecraftVersion.Release(1, 21, 0))),
        )

        // The card's short form since MCO-454 (board VA2).
        assertEquals("1.21+ · author unknown", versionsAndCreditSummary(unknown))
        assertEquals(
            "All versions · by Mossbottom",
            versionsAndCreditSummary(DesignFormData(author = Author.SingleAuthor("Mossbottom"), versions = DesignVersions.fromRange(MinecraftVersionRange.Unbounded)))
        )
        // Board VA1 (MCO-454): a new design's versions are not chosen, which is not "All versions".
        // A credit nobody gave is said to be unset, never filled with the uploader's name.
        assertEquals("Versions not chosen · credit not set", versionsAndCreditSummary(DesignFormData()))
    }

    private fun team(vararg names: String) =
        Author.Team(names.mapIndexed { order, name -> Author.TeamAuthor(name, order, "", emptyList()) })

    private fun render(author: Author?) = createHTML().div { creditFields(author, "Pebblewick") }

    private fun checkedValue(html: String): String? =
        Regex("""<input[^>]*type="radio"[^>]*>""").findAll(html).map { it.value }
            .firstOrNull { "checked" in it }
            ?.let { Regex("""value="([^"]+)"""").find(it)?.groupValues?.get(1) }

    private fun params(vararg pairs: Pair<String, String>) = Parameters.build { pairs.forEach { (k, v) -> append(k, v) } }
}
