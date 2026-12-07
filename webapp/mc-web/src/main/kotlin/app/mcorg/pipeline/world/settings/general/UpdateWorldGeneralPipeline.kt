package app.mcorg.pipeline.world.settings.general

import app.mcorg.pipeline.Result
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.world.commonsteps.GetWorldStep
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.templated.settings.worldGeneralFormFragment
import app.mcorg.presentation.utils.getWorldId
import app.mcorg.presentation.utils.respondHtml
import io.ktor.http.Parameters
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receiveParameters

/**
 * PATCH /worlds/{worldId}/settings/general: the General section's one Save (MCO-731).
 *
 * Takes `name`, `description`, `farmScaleThreshold`, `preferredWoodSpecies` and the two duper
 * boxes (`suggestTntDupers`, `suggestBlockDupers`, MCO-484) together. Every
 * field is validated before anything is written, and every failure is reported at once, each beside
 * its field, so a Save with two wrong fields says so twice rather than once per attempt. The four
 * writes then run in turn through the steps the per-field routes already use, so the wood
 * preference still drops the world's stored plans when it changes (MCO-578). They are separate
 * statements, not one transaction: validation has passed by then, so what remains is a database
 * failure, which the error page reports.
 *
 * Answers with the form again, drawn from what the database now holds, and "Saved" beside Save.
 */
suspend fun ApplicationCall.handleUpdateWorldGeneral() {
    val parameters = receiveParameters()
    val worldId = getWorldId()

    handlePipeline(
        onSuccess = { world -> respondHtml(worldGeneralFormFragment(world)) },
    ) {
        val validated = ValidateWorldGeneralInputStep.run(parameters)
        UpdateWorldNameStep(worldId).run(validated.name)
        UpdateWorldDescriptionStep(worldId).run(validated.description)
        UpdateFarmScaleThresholdStep(worldId).run(validated.farmScaleThreshold)
        UpdatePreferredWoodSpeciesStep(worldId).run(validated.preferredWoodSpecies)
        UpdateSuggestedDupersStep(worldId).run(validated.suggestedDupers)
        GetWorldStep.run(worldId)
    }
}

data class WorldGeneralInput(
    val name: String,
    val description: String,
    val farmScaleThreshold: Int,
    val preferredWoodSpecies: String?,
    val suggestedDupers: SuggestedDupers = SuggestedDupers(tnt = true, blocks = true),
)

/** The four fields' own validators, run together so every failure is reported at once. */
object ValidateWorldGeneralInputStep : app.mcorg.pipeline.Step<Parameters, AppFailure.ValidationError, WorldGeneralInput> {
    override suspend fun process(input: Parameters): Result<AppFailure.ValidationError, WorldGeneralInput> {
        val name = ValidateWorldNameInputStep.process(input)
        val description = ValidateWorldDescriptionInputStep.process(input)
        val threshold = ValidateFarmScaleThresholdStep.process(input)
        val species = ValidatePreferredWoodSpeciesStep.process(input)

        val errors = buildList<ValidationFailure> {
            (name as? Result.Failure)?.let { addAll(it.error.errors) }
            (description as? Result.Failure)?.let { addAll(it.error.errors) }
            (threshold as? Result.Failure)?.let { addAll(it.error.errors) }
            (species as? Result.Failure)?.let { addAll(it.error.errors) }
        }
        if (errors.isNotEmpty()) return Result.failure(AppFailure.ValidationError(errors))

        return Result.success(
            WorldGeneralInput(
                name = (name as Result.Success).value,
                description = (description as Result.Success).value,
                farmScaleThreshold = (threshold as Result.Success).value,
                preferredWoodSpecies = (species as Result.Success).value,
                suggestedDupers = (ReadSuggestedDupersStep.process(input) as Result.Success).value,
            )
        )
    }
}
