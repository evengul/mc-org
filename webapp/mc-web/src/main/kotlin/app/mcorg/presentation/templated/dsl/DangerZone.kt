package app.mcorg.presentation.templated.dsl

import kotlinx.html.FlowContent
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.p

/**
 * The last section of a settings page or of Profile (MCO-730): an ordinary section rule above it,
 * a heading that is the verb in sentence case ("Delete world"), one [sentence] with the numbers of
 * what goes with it, and the red button. The button is the only red; there is no box, fill or glyph.
 * The type-the-name confirm lives on the button, not here.
 *
 * Callers build the sentence with [worldDeletionSentence], [projectDeletionSentence] or
 * [accountDeletionSentence], so the wording is one place and tested.
 */
fun FlowContent.dangerZone(
    title: String,
    sentence: String,
    id: String? = null,
    block: FlowContent.() -> Unit,
) {
    div("danger-zone") {
        if (id != null) this.id = id
        sectionHeading(title, classes = "danger-zone__title")
        p("danger-zone__sentence") { +sentence }
        div("danger-zone__content") {
            block()
        }
    }
}

private fun count(n: Int, one: String, many: String = one + "s") = "$n ${if (n == 1) one else many}"

private fun andList(parts: List<String>): String = when (parts.size) {
    0 -> ""
    1 -> parts[0]
    else -> parts.dropLast(1).joinToString(", ") + " and " + parts.last()
}

/** "for you" with one member, "for both members" with two, "for all 5 members" beyond. */
private fun forMembers(members: Int): String = when {
    members <= 1 -> "for you"
    members == 2 -> "for both members"
    else -> "for all $members members"
}

/**
 * What goes with a world. [members] counts everyone who can open it (a banned member cannot).
 */
fun worldDeletionSentence(projects: Int, members: Int): String =
    if (projects <= 0) {
        "It has no projects, so only the world itself goes, ${forMembers(members)}."
    } else {
        val its = if (projects == 1) "its" else "their"
        "Its ${count(projects, "project")} and $its tasks and resources go with it, ${forMembers(members)}."
    }

/**
 * What goes with a project. A count of zero is left out. With no resources and no tasks, a farm
 * that supplies something says what leaves the roadmap with it; one with nothing says so.
 */
fun projectDeletionSentence(resources: Int, tasks: Int, outputs: Int): String {
    val parts = buildList {
        if (resources > 0) add(count(resources, "resource"))
        if (tasks > 0) add(count(tasks, "task"))
    }
    return when {
        parts.isNotEmpty() -> "Its ${andList(parts + "the progress on them")} go with it."
        outputs > 0 -> "Its ${count(outputs, "output")} ${if (outputs == 1) "leaves" else "leave"} the roadmap with it."
        else -> "Nothing else goes with it."
    }
}

/** One of the deleting player's worlds, and whether anyone else can still open it. */
data class AccountWorld(val name: String, val hasOtherMembers: Boolean)

/**
 * What goes with an account. Worlds with other members stay with them; a world the player is the
 * only member of goes, and is named.
 */
fun accountDeletionSentence(worlds: List<AccountWorld>): String {
    val kept = worlds.count { it.hasOtherMembers }
    val sole = worlds.filterNot { it.hasOtherMembers }.map { it.name }
    val sentences = mutableListOf("Your designs and comments go with it.")
    if (kept > 0) {
        val stay = if (kept == 1) "stays with its other members" else "stay with their other members"
        sentences += "Your ${count(kept, "world")} $stay."
    }
    when (sole.size) {
        0 -> Unit
        1 -> sentences += "Your world ${sole[0]} goes with it, as you are its only member."
        else -> sentences += "Your worlds ${andList(sole)} go with it, as you are the only member of each."
    }
    return sentences.joinToString(" ")
}
