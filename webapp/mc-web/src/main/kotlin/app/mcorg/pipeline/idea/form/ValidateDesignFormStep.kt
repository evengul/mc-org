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
import app.mcorg.pipeline.idea.validators.ValidateIdeaMinecraftVersionStep
import app.mcorg.pipeline.idea.validators.ValidateIdeaNameStep
import app.mcorg.pipeline.idea.validators.ValidateIdeaProductionsStep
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
        val params = input.params
        val errors = buildList {
            (ValidateIdeaNameStep.process(params) as? Result.Failure)?.let { add(it.error) }
            (ValidateIdeaDescriptionStep.process(params) as? Result.Failure)?.let { add(it.error) }
            (ValidateIdeaDifficultyStep.process(params) as? Result.Failure)?.let { add(it.error) }
            (ValidateIdeaAuthorStep(input.selfName).process(params) as? Result.Failure)?.let { add(it.error) }

            // No range type is no answer. The step itself defaults a missing type to "lowerBounded"
            // for the item search that shares it, so it is only asked once there is an answer.
            if (!params["versionRangeType"].isNullOrBlank()) {
                (ValidateIdeaMinecraftVersionStep.process(params) as? Result.Failure)?.let { addAll(it.error) }
            }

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
