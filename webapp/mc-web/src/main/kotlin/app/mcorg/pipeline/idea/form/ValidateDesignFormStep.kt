package app.mcorg.pipeline.idea.form

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.validators.ValidateIdeaAuthorStep
import app.mcorg.pipeline.idea.validators.ValidateIdeaCategoryDataStep
import app.mcorg.pipeline.idea.validators.ValidateIdeaCategoryStep
import app.mcorg.pipeline.idea.validators.ValidateIdeaDescriptionStep
import app.mcorg.pipeline.idea.validators.ValidateIdeaDifficultyStep
import app.mcorg.pipeline.idea.validators.ValidateIdeaNameStep
import app.mcorg.pipeline.idea.validators.ValidateIdeaProductionsStep
import app.mcorg.domain.model.minecraft.MinecraftVersion
import io.ktor.http.Parameters

/**
 * What stops a save of the design form (MCO-640): a missing name or category, and answers that are
 * malformed rather than missing — a name of two letters, a version that is not a version, a
 * colliding mode name, "Someone else" made it with no name given.
 *
 * Nothing that is merely unanswered stops a save. Difficulty, credit, a version range, materials and
 * what it makes may all be left for later; the ones sharing needs are [sharingNeeds]' to report.
 *
 * Always succeeds: the failures are the value, and an empty list means the form may be saved.
 */
data class ValidateDesignFormInput(val params: Parameters, val selfName: String)

object ValidateDesignFormStep : Step<ValidateDesignFormInput, AppFailure, List<ValidationFailure>> {
    override suspend fun process(input: ValidateDesignFormInput): Result<AppFailure, List<ValidationFailure>> {
        // Item ids are checked against the versions Works in claims, widest first (MCO-454).
        val params = input.params.scopedToWorksIn()
        val errors = buildList {
            (ValidateIdeaNameStep.process(params) as? Result.Failure)?.let { add(it.error) }
            (ValidateIdeaDescriptionStep.process(params) as? Result.Failure)?.let { add(it.error) }
            (ValidateIdeaDifficultyStep.process(params) as? Result.Failure)?.let { add(it.error) }
            (ValidateIdeaAuthorStep(input.selfName).process(params) as? Result.Failure)?.let { add(it.error) }

            addAll(worksInFailures(params))
            addAll(creditFailures(params))

            // A non-numeric or negative rate is dropped while the form is parsed, and a design that
            // produces nothing is the normal case rather than an error. What *is* rejected is a
            // colliding mode name and an item id the catalog does not have.
            (ValidateIdeaProductionsStep().process(params) as? Result.Success)?.let { addAll(it.value) }

            when (val category = ValidateIdeaCategoryStep.process(params)) {
                is Result.Failure -> add(category.error)
                is Result.Success -> (ValidateIdeaCategoryDataStep(category.value).process(params) as? Result.Failure)
                    ?.let { addAll(it.error) }
            }
        }
        return Result.success(errors)
    }
}

/**
 * What is malformed in Works in (MCO-454): a version that is not one, and a range that ends before
 * it starts. Neither is ever read as "all versions". Overlapping ranges and a missing note are not
 * here: they save, and sharing asks for them ([sharingNeeds]).
 */
internal fun worksInFailures(params: Parameters): List<ValidationFailure> {
    if (params[WORKS_IN_PARAM] != "some") return emptyList()
    return postedVersionRanges(params).flatMap { row ->
        fun read(value: String) = value.takeIf { it.isNotEmpty() }?.let { runCatching { MinecraftVersion.Release.fromString(it) }.getOrNull() }
        val fromField = "$VERSION_RANGE_PARAM[${row.index}][from]"
        val toField = "$VERSION_RANGE_PARAM[${row.index}][to]"
        val from = read(row.from)
        val to = read(row.to)
        buildList {
            if (row.from.isNotEmpty() && from == null) add(ValidationFailure.CustomValidation(fromField, "That isn't a version."))
            if (row.to.isNotEmpty() && to == null) add(ValidationFailure.CustomValidation(toField, "That isn't a version."))
            if (from != null && to != null && to < from) {
                add(ValidationFailure.CustomValidation(toField, "A range can't end before it starts."))
            }
        }
    }
}

/** A credit row that names people but not what they did (MCO-837): kept, rather than dropping the names. */
internal fun creditFailures(params: Parameters): List<ValidationFailure> =
    creditsWithoutRole(params).map {
        ValidationFailure.CustomValidation("$DESIGN_CREDIT_PARAM[${it.index}][role]", "Say what they did, such as \"Inspiration\".")
    }
