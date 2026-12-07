package app.mcorg.pipeline.project

import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.presentation.handler.handlePipeline
import app.mcorg.presentation.hxInclude
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.utils.getIdeaId
import app.mcorg.presentation.utils.getUser
import app.mcorg.presentation.utils.hxSwap
import app.mcorg.presentation.utils.respondHtml
import io.ktor.server.application.ApplicationCall
import kotlinx.html.id
import kotlinx.html.option
import kotlinx.html.select
import kotlinx.html.stream.createHTML
import kotlinx.serialization.json.Json

suspend fun ApplicationCall.handleGetSelectWorldForIdeaImportFragment() {
    val userId = this.getUser().id
    val ideaId = this.getIdeaId()

    handlePipeline(
        onSuccess = { worldsList ->
            respondHtml(createHTML().select {
                id = "import-idea-selector"
                name = "worldId"

                // Picking a world used to import immediately. It now opens the review
                // screen (MCO-306) — a plain navigation, so the page is reloadable and the
                // import only happens when the user says so there.
                attributes["onchange"] =
                    "if (this.value) window.location.assign('${Link.Ideas.single(ideaId)}/import/review?worldId=' + encodeURIComponent(this.value))"

                option {
                    value = ""
                    selected = true
                    if (worldsList.isEmpty()) {
                        disabled = true
                        + "No compatible worlds available"
                    } else {
                        + "Select a world"
                    }
                }
                for ((worldId, worldName) in worldsList) {
                    option {
                        value = worldId.toString()
                        +worldName
                    }
                }
            })
        }
    ) {
        val versionRange = GetIdeaVersionRangeStep.run(ideaId)
        GetPermittedWorldsStep.run(versionRange to userId)
    }
}

private val GetIdeaVersionRangeStep = DatabaseSteps.query<Int, MinecraftVersionRange>(
    sql = SafeSQL.select("SELECT minecraft_version_range from ideas WHERE id = ?"),
    parameterSetter = { statement, ideaId -> statement.setInt(1, ideaId) },
    resultMapper = {
        if (it.next()) {
            // A range not chosen yet (MCO-640) claims no limit: every world is offered.
            it.getString("minecraft_version_range")
                ?.let { range -> Json.decodeFromString(MinecraftVersionRange.serializer(), range) }
                ?: MinecraftVersionRange.Unbounded
        } else {
            MinecraftVersionRange.Unbounded
        }
    }
)

private object GetPermittedWorldsStep : Step<Pair<MinecraftVersionRange, Int>, AppFailure.DatabaseError, List<Pair<Int, String>>> {
    override suspend fun process(input: Pair<MinecraftVersionRange, Int>): Result<AppFailure.DatabaseError, List<Pair<Int, String>>> {
        return DatabaseSteps.query<Pair<MinecraftVersionRange, Int>, List<Pair<Int, String>>>(
            sql = SafeSQL.select("SELECT world.id, world.name, world.version from world JOIN world_members on world.id = world_members.world_id WHERE world_members.user_id = ? AND world_members.world_role <= 10"),
            parameterSetter = { statement, (_, userId) -> statement.setInt(1, userId) },
            resultMapper = {
                buildList {
                    while (it.next()) {
                        val worldId = it.getInt("id")
                        val worldName = it.getString("name")
                        val version = MinecraftVersion.fromString(it.getString("version"))
                        if (input.first.contains(version)) {
                            add(Pair(worldId, worldName))
                        }
                    }
                }
            }
        ).process(input)
    }
}
