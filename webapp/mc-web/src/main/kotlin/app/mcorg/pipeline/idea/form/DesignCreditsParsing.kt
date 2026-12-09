package app.mcorg.pipeline.idea.form

import app.mcorg.domain.model.idea.DesignCredit
import io.ktor.http.Parameters

/** A credit row's field names (MCO-837): `designCredit[i][role]` and `designCredit[i][names]`. */
internal const val DESIGN_CREDIT_PARAM = "designCredit"

/**
 * One credit row as posted. The index is positional only, like a Works in row's: rows are added and
 * removed in the page, so gaps are normal and nothing may reference it.
 */
internal data class PostedCredit(val index: String, val role: String, val names: String)

internal fun postedCredits(params: Parameters): List<PostedCredit> =
    params.names()
        .filter { it.startsWith("$DESIGN_CREDIT_PARAM[") }
        .map { it.removePrefix("$DESIGN_CREDIT_PARAM[").substringBefore("]") }
        .distinct()
        .sortedWith(compareBy({ it.toIntOrNull() ?: Int.MAX_VALUE }, { it }))
        .map { i ->
            PostedCredit(
                index = i,
                role = params["$DESIGN_CREDIT_PARAM[$i][role]"]?.trim().orEmpty(),
                names = params["$DESIGN_CREDIT_PARAM[$i][names]"]?.trim().orEmpty(),
            )
        }

/**
 * What an archive writes where nobody knows the name: "Unknown", and Discord's "unknown-user" for a
 * deleted account. Never kept as a name (MCO-453); a role left with no names is an unknown credit.
 */
private val UNKNOWN_NAMES = setOf("unknown", "unknown-user", "unknown user")

/**
 * "AcaciaMeow, Mangelious, Oawa, viommm" as names, in that order. Commas separate them, as the posts
 * write them; a Minecraft name cannot hold one.
 */
internal fun parseCreditNames(text: String): List<String> =
    text.split(",").map { it.trim() }.filter { it.isNotEmpty() && it.lowercase() !in UNKNOWN_NAMES }

/**
 * The credit rows as [DesignCredit]s, in the order they stand. A blank row is dropped; a row with
 * names and no role is kept out here and refused by [ValidateDesignFormStep], so no name is lost
 * silently.
 */
internal fun parseDesignCredits(params: Parameters): List<DesignCredit> =
    postedCredits(params)
        .filter { it.role.isNotEmpty() }
        .map { DesignCredit(it.role, parseCreditNames(it.names)) }

/** Rows that name people but not what they did. */
internal fun creditsWithoutRole(params: Parameters): List<PostedCredit> =
    postedCredits(params).filter { it.role.isEmpty() && it.names.isNotEmpty() }
