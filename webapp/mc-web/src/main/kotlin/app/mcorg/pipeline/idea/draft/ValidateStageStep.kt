package app.mcorg.pipeline.idea.draft

import app.mcorg.pipeline.Step
import app.mcorg.pipeline.Result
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
import app.mcorg.presentation.templated.idea.createwizard.DraftWizardStage
import io.ktor.http.Parameters

/** [selfName] is who "I did" credits: the signed-in player's Minecraft name. */
data class ValidateStageInput(val stage: DraftWizardStage, val params: Parameters, val selfName: String)

/**
 * Validates the form parameters for a given wizard stage.
 * Returns a Success with the list of validation failures (may be empty).
 * Always succeeds — failures are represented as an empty or non-empty list, not a pipeline failure.
 */
object ValidateStageStep : Step<ValidateStageInput, AppFailure, List<ValidationFailure>> {
    override suspend fun process(input: ValidateStageInput): Result<AppFailure, List<ValidationFailure>> {
        val errors = when (input.stage) {
            DraftWizardStage.BASIC_INFO -> buildList {
                (ValidateIdeaNameStep.process(input.params) as? Result.Failure)?.let { add(it.error) }
                (ValidateIdeaDescriptionStep.process(input.params) as? Result.Failure)?.let { add(it.error) }
                (ValidateIdeaDifficultyStep.process(input.params) as? Result.Failure)?.let { add(it.error) }
            }
            DraftWizardStage.AUTHOR_INFO -> buildList {
                (ValidateIdeaAuthorStep(input.selfName).process(input.params) as? Result.Failure)?.let { add(it.error) }
            }
            DraftWizardStage.VERSION_COMPATIBILITY ->
                (ValidateIdeaMinecraftVersionStep.process(input.params) as? Result.Failure)?.error ?: emptyList()
            DraftWizardStage.ITEM_REQUIREMENTS -> emptyList()
            // A non-numeric or negative rate is still dropped while the draft JSON is built, and an
            // idea that produces nothing is the normal case rather than an error. What *is* rejected
            // is a colliding mode name and an item id the catalog does not have — both of which
            // used to surface as either a 23505 rollback or nothing at all. See the step's doc.
            DraftWizardStage.PRODUCTIONS ->
                (ValidateIdeaProductionsStep().process(input.params) as? Result.Success)?.value ?: emptyList()
            DraftWizardStage.CATEGORY_FIELDS -> buildList {
                val categoryResult = ValidateIdeaCategoryStep.process(input.params)
                if (categoryResult is Result.Failure) {
                    add(categoryResult.error)
                } else if (categoryResult is Result.Success) {
                    val dataResult = ValidateIdeaCategoryDataStep(categoryResult.value).process(input.params)
                    if (dataResult is Result.Failure) addAll(dataResult.error)
                }
            }
            DraftWizardStage.REVIEW -> emptyList()
        }
        return Result.success(errors)
    }
}
