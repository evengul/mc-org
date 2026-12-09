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

/** What a role and a row's names may hold, as the inputs' `maxlength` says. */
internal const val CREDIT_ROLE_MAX = 100
internal const val CREDIT_NAMES_MAX = 500

/** The rows that say anything, in the order they stand. A row's position here is its index on the re-rendered form. */
private fun filledCredits(params: Parameters): List<PostedCredit> =
    postedCredits(params).filter { it.role.isNotEmpty() || it.names.isNotEmpty() }

/**
 * The credit rows as [DesignCredit]s, in the order they stand. A blank row is dropped. A row with
 * names and no role is kept, so a refused save draws it again with the names typed; it is refused
 * by [ValidateDesignFormStep] and never saved ([DesignFormData.toCreateInput]).
 */
internal fun parseDesignCredits(params: Parameters): List<DesignCredit> =
    filledCredits(params).map { DesignCredit(it.role.take(CREDIT_ROLE_MAX), parseCreditNames(it.names.take(CREDIT_NAMES_MAX))) }

/**
 * The field each row that names people but not what they did is refused at, by its position, which
 * is the index the re-rendered form gives it.
 */
internal fun creditRowsWithoutRole(params: Parameters): List<String> =
    filledCredits(params).withIndex().filter { it.value.role.isEmpty() }.map { "$DESIGN_CREDIT_PARAM[${it.index}][role]" }
