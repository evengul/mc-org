package app.mcorg.presentation.templated.settings

import app.mcorg.presentation.templated.dsl.dangerButton
import app.mcorg.domain.model.world.World
import app.mcorg.presentation.hxDeleteWithConfirm
import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.dangerZone
import app.mcorg.presentation.templated.dsl.worldDeletionSentence
import kotlinx.html.ButtonType
import kotlinx.html.DIV
import kotlinx.html.button
import kotlinx.html.classes

fun DIV.dangerSection(world: World, projectCount: Int, memberCount: Int) {
    dangerZone(
        title = "Delete world",
        id = "delete",
        sentence = worldDeletionSentence(projectCount, memberCount),
    ) {
        dangerButton {
            type = ButtonType.button
            hxDeleteWithConfirm(
                url = Link.Worlds.world(world.id).settings().to,
                title = "Delete world",
                confirmLabel = "Delete world",
                description = "Every project in \"${world.name}\", with its tasks and resources, is deleted for every member.",
                confirmText = world.name,
            )
            +"Delete world"
        }
    }
}
