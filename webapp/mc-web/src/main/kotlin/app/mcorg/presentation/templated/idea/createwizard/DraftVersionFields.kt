package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.idea.toParams
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.presentation.hxGet
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.hxTrigger
import kotlinx.html.FlowContent
import kotlinx.html.div
import kotlinx.html.id
import kotlinx.html.label
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.select
import kotlinx.html.span


fun FlowContent.draftVersionFields(data: DesignFormData, supportedVersions: List<MinecraftVersion.Release>) {
    val versionRange = data.versionRange

    // Not chosen yet is "". "All versions" is an answer; it is not what a design starts with,
    // because a range its author chose is one of the things sharing needs (MCO-640).
    val selectedType = versionRange?.toParams()?.type.orEmpty()

    div {
        label {
            htmlFor = "draft-version-type"
            +"Works in Minecraft version"
        }
        select(classes = "form-control") {
            id = "draft-version-type"
            name = "versionRangeType"
            hxGet("/designs/create/version-fields")
            hxTrigger("change")
            hxTarget("#version-fields")
            hxSwap("innerHTML")
            attributes["hx-vals"] = "js:{versionRangeType: event.target.value}"
            option {
                value = ""
                selected = selectedType == ""
                +"Not chosen yet"
            }
            option {
                value = "unbounded"
                selected = selectedType == "unbounded"
                +"All versions"
            }
            option {
                value = "lowerBounded"
                selected = selectedType == "lowerBounded"
                +"From a version onwards"
            }
            option {
                value = "upperBounded"
                selected = selectedType == "upperBounded"
                +"Up to a version"
            }
            option {
                value = "bounded"
                selected = selectedType == "bounded"
                +"Specific range"
            }
        }
        fieldError("versionRangeType")
    }

    div {
        id = "version-fields"
        versionBoundFields(supportedVersions, versionRange)
    }
}
