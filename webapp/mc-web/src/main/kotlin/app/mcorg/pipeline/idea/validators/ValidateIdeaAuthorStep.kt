package app.mcorg.pipeline.idea.validators

import app.mcorg.domain.model.idea.Author
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.ValidationFailure
import io.ktor.http.*

/** The form's "Who made it" answers, as the `credit` radio posts them (MCO-453). */
enum class CreditAnswer(val value: String) {
    SELF("self"),
    OTHER("other"),
    UNKNOWN("unknown");

    companion object {
        const val PARAM = "credit"
        const val NAMES_PARAM = "creditNames"

        /** Who else made it, under "I did" — kept apart from [NAMES_PARAM] so each answer reads only its own fields. */
        const val WITH_NAMES_PARAM = "creditWithNames"

        fun of(value: String?): CreditAnswer? = entries.firstOrNull { it.value == value?.trim() }
    }
}

/**
 * Reads "Who made it" into an [Author], or null when it has not been answered.
 *
 * No answer is a legitimate state for a design still being written — it is never filled in with
 * the person saving it, which is how a blank field used to credit the sourcer with a stranger's
 * design. [selfName] is used only when they say they made it themselves; under "I did" it comes
 * first, followed by anyone they made it with.
 */
fun parseCredit(params: Parameters, selfName: String): Author? = when (CreditAnswer.of(params[CreditAnswer.PARAM])) {
    CreditAnswer.SELF -> credit(listOf(selfName) + names(params, CreditAnswer.WITH_NAMES_PARAM))
    CreditAnswer.UNKNOWN -> Author.Unknown
    CreditAnswer.OTHER -> credit(names(params, CreditAnswer.NAMES_PARAM))
    null -> null
}

private fun names(params: Parameters, param: String): List<String> =
    params.getAll(param).orEmpty().map { it.trim() }.filter { it.isNotEmpty() }

/** One name is a single author; several are a team, in the order they were given. */
private fun credit(names: List<String>): Author? = when (names.size) {
    0 -> null
    1 -> Author.SingleAuthor(names.single())
    else -> Author.Team(names.mapIndexed { order, name -> Author.TeamAuthor(name, order, "", emptyList()) })
}

/**
 * What a design needs before it is saved as one: a credit, which is a name or "unknown" as a
 * deliberate answer. A draft can be kept without it.
 */
class ValidateIdeaAuthorStep(private val selfName: String) : Step<Parameters, ValidationFailure, Author> {
    override suspend fun process(input: Parameters): Result<ValidationFailure, Author> {
        parseCredit(input, selfName)?.let { return Result.success(it) }
        return Result.failure(
            if (CreditAnswer.of(input[CreditAnswer.PARAM]) == CreditAnswer.OTHER) {
                ValidationFailure.CustomValidation(
                    CreditAnswer.NAMES_PARAM,
                    "Give their name, or pick \"I don't know who made it\"."
                )
            } else {
                ValidationFailure.CustomValidation(
                    CreditAnswer.PARAM,
                    "Say who made it, or that you don't know."
                )
            }
        )
    }
}
