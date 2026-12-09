package app.mcorg.presentation.templated.settings

import app.mcorg.presentation.templated.dsl.Link
import app.mcorg.presentation.templated.dsl.sectionHeading
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.domain.model.world.World
import app.mcorg.pipeline.world.settings.general.WorldVersionImpact
import app.mcorg.presentation.*
import app.mcorg.presentation.templated.dsl.ALERT_CONTAINER_ID
import app.mcorg.presentation.templated.dsl.AlertType
import app.mcorg.presentation.templated.dsl.createAlert
import app.mcorg.presentation.templated.dsl.settingsSection
import kotlinx.html.*
import kotlinx.html.stream.createHTML
import app.mcorg.engine.plan.MemberPrior

const val GENERAL_FORM_ID = "world-general-form"

/**
 * The General section's one form (MCO-731): name, description, the farm-scale threshold, the
 * wood the world farms and which dupers it is suggested (MCO-484), saved together by one Save. Nothing here sends a request on a keystroke;
 * `dirty-form.js` shows "Unsaved changes" while a field differs from what is stored, and the
 * response to Save is this form again, drawn from what the database now holds, with "Saved".
 *
 * The game version is not in it: it has its own preflight and its own Switch button
 * ([worldVersionForm]), and a form cannot hold another form.
 */
fun FlowContent.worldGeneralForm(world: World, saved: Boolean = false) {
    form(classes = "settings-form settings-form--general") {
        id = GENERAL_FORM_ID
        encType = FormEncType.applicationXWwwFormUrlEncoded
        attributes["data-dirty-form"] = ""
        hxPatch(Link.Worlds.world(world.id).settings().to + "/general")
        hxTarget("this")
        hxSwap("outerHTML")

        div("input-group") {
            label {
                htmlFor = "world-name-input"
                +"World name"
                span("required-indicator") { +"*" }
            }
            input(classes = "form-control") {
                name = "name"
                id = "world-name-input"
                type = InputType.text
                value = world.name
                required = true
                minLength = "3"
                maxLength = "100"
            }
            fieldError("name")
        }

        div("input-group") {
            label {
                htmlFor = "world-description-input"
                +"World description"
            }
            textArea(classes = "form-control") {
                name = "description"
                id = "world-description-input"
                maxLength = "500"
                +world.description
            }
            fieldError("description")
        }

        div("input-group") {
            label {
                htmlFor = "world-farm-scale-input"
                +"Worth a farm above"
            }
            input(classes = "form-control") {
                name = "farmScaleThreshold"
                id = "world-farm-scale-input"
                type = InputType.number
                value = world.farmScaleThreshold.toString()
                required = true
                min = "1"
                max = "10000000"
            }
            p("settings-form__helper subtle") {
                +"Raw materials a project needs this many of are marked as worth building a farm for. "
                +"The default, 1,728, is one shulker box."
            }
            fieldError("farmScaleThreshold")
        }

        div("input-group") {
            label {
                htmlFor = "world-wood-species-select"
                +"Wood you farm"
            }
            select(classes = "form-control") {
                name = "preferredWoodSpecies"
                id = "world-wood-species-select"

                // Empty is a real answer, and the default one: it means "keep asking me".
                option {
                    value = ""
                    selected = world.preferredWoodSpecies == null
                    +"Ask me each time"
                }
                MemberPrior.SPECIES.forEach { species ->
                    option {
                        value = species
                        selected = species == world.preferredWoodSpecies
                        +species.split('_').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
                    }
                }
            }
            p("settings-form__helper subtle") {
                +"Used wherever a recipe accepts any wood, so the plan stops asking once per tag. "
                +"A project keeps what it asked for: a build that needs oak planks still needs oak planks. "
                +"Bamboo answers plank and slab recipes but not ones needing a log, so those keep asking."
            }
            fieldError("preferredWoodSpecies")
        }

        // MCO-484, frame D2. A fieldset, since the two boxes answer one question.
        fieldSet("input-group settings-form__checks") {
            legend("settings-form__legend") { +"Designs Seam suggests" }
            label("settings-form__check") {
                input(type = InputType.checkBox, name = "suggestTntDupers") {
                    id = "world-suggest-tnt-dupers"
                    checked = world.suggestTntDupers
                }
                +" Designs that dupe TNT"
            }
            label("settings-form__check") {
                input(type = InputType.checkBox, name = "suggestBlockDupers") {
                    id = "world-suggest-block-dupers"
                    checked = world.suggestBlockDupers
                }
                +" Designs that dupe other blocks"
            }
            p("settings-form__helper subtle") {
                +"Farm suggestions leave out what you untick. The Designs page lists every design and has a duping "
                +"filter of its own, and you can import any of them."
            }
        }

        div("settings-form__save") {
            primaryButton {
                type = ButtonType.submit
                +"Save"
            }
            // Drawn in amber, and the words carry the state: colour is not the only signal.
            span("settings-form__unsaved is-hidden") {
                attributes["data-dirty-flag"] = ""
                +"Unsaved changes"
            }
            if (saved) {
                span("settings-form__saved") {
                    attributes["role"] = "status"
                    +"Saved"
                }
            }
        }
    }
}

/** The response to Save: the form again, with "Saved" beside the button. */
fun worldGeneralFormFragment(world: World): String = createHTML().div { worldGeneralForm(world, saved = true) }
    .removePrefix("<div>").removeSuffix("</div>")

const val VERSION_IMPACT_ID = "world-version-impact"

/**
 * MCO-157: the Game Version selector, and the preflight that stands between it and the switch.
 *
 * Changing the select does *not* switch the version — it asks the server what switching would
 * cost, and renders the answer into [VERSION_IMPACT_ID]. Only the confirm button in that fragment
 * PATCHes. The two-step shape is the whole point: a world's stored item ids are the one thing a
 * version change can strand (see `WorldVersionImpact`), and the moment to see that list is before
 * the change, not after.
 */
fun FORM.worldVersionForm(world: World, supportedVersions: List<MinecraftVersion.Release>) {
    id = "world-version-form"
    classes += "settings-form"
    encType = FormEncType.applicationXWwwFormUrlEncoded

    label {
        htmlFor = "world-version-select"
        +"Game version"
    }
    select(classes = "form-control") {
        name = "version"
        id = "world-version-select"
        hxGet("/worlds/${world.id}/settings/version/impact")
        hxTarget("#$VERSION_IMPACT_ID")
        hxSwap("innerHTML")
        hxTrigger("change")

        // Only versions this instance has ingested: anything else has an empty item catalog,
        // which the endpoint rejects for the same reason.
        supportedVersions.forEach { version ->
            option {
                value = version.toString()
                selected = version.toString() == world.version.toString()
                +version.toString()
            }
        }
    }
    p("settings-form__helper subtle") {
        +"Pick a version to see what changes before switching. Projects, plans and progress are kept."
    }
    div { id = VERSION_IMPACT_ID }
}

/**
 * The preflight answer, swapped in under the selector.
 *
 * A null [impact] means the selection is the version the world is already on — say nothing and
 * offer nothing, so re-picking the current version quietly clears a previous preview.
 */
fun versionImpactFragment(worldId: Int, impact: WorldVersionImpact?): String =
    createHTML().div("version-impact") {
        if (impact != null) versionImpactBody(worldId, impact)
    }

private fun FlowContent.versionImpactBody(worldId: Int, impact: WorldVersionImpact) {
    if (impact.isEmpty) {
        div("callout callout--success") {
            div("callout__body") {
                span("callout__lead") { +"Safe to switch." }
                +" Nothing in this world is lost by switching to ${impact.version}."
            }
        }
    } else {
        div("callout") {
            div("callout__body") {
                span("callout__lead") { +"Switching leaves items missing." }
                p {
                    +"Minecraft ${impact.version} does not have "
                    +countPhrase(impact.itemCount, "item")
                    +" this world still refers to, across "
                    +countPhrase(impact.projectCount, "project")
                    +". They are kept, and the plan shows them as missing so you can swap them."
                }
                impact.projects.forEach { project ->
                    div("version-impact__project") {
                        sectionHeading(project.projectName)
                        ul("version-impact__items") {
                            project.items.forEach { item ->
                                li {
                                    span("version-impact__item-name") { +item.name }
                                    span("subtle") {
                                        +" · ${item.usages.joinToString(", ") { it.label }}"
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    div("version-impact__actions") {
        primaryButton(small = true) {
            type = ButtonType.button
            hxPatch("/worlds/$worldId/settings/version")
            // The select is the single source for which version is being switched to, so the
            // button cannot drift from the preview the user just read.
            hxInclude("#world-version-select")
            hxTarget("#$ALERT_CONTAINER_ID")
            hxSwap("afterbegin")
            // htmx 4 queues a second click behind the first rather than dropping it, so a
            // double click would switch twice. Disabled until the answer removes the button.
            attributes["hx-disable"] = "this"
            +"Switch to ${impact.version}"
        }
    }
}

private fun countPhrase(count: Int, noun: String): String =
    if (count == 1) "1 $noun" else "$count ${noun}s"

const val VERSION_GAP_NOTICE_ID = "world-version-gap-notice"

/**
 * The same gap list, shown unprompted when the world's *current* version already strands ids —
 * a world can arrive here by a switch made earlier, and the notice should not depend on having
 * just used the selector.
 *
 * The slot is always rendered, hidden when there is nothing to say, so a switch's answer has an
 * element to replace whether the notice appears, stays or goes ([versionSwitchedFragment]).
 */
fun FlowContent.currentVersionGapNotice(impact: WorldVersionImpact?, outOfBand: Boolean = false) {
    val gap = impact?.takeUnless { it.isEmpty }
    // No `callout` class on the empty slot: its `display: flex` would override `hidden`.
    div(if (gap == null) null else "callout") {
        id = VERSION_GAP_NOTICE_ID
        if (outOfBand) hxOutOfBands("true")
        if (gap == null) {
            hidden = true
            return@div
        }
        div("callout__body") {
            span("callout__lead") { +"Items missing." }
            +" This world refers to "
            +countPhrase(gap.itemCount, "item")
            +" that Minecraft ${gap.version} does not have. They show as missing in the affected plans."
        }
    }
}

/**
 * MCO-717: the answer to the Switch button. Its target is the alert container, so the alert is the
 * main swap; the preview it came from is emptied and the current-version notice redrawn out of
 * band, or the page would keep offering a switch to the version the world is already on.
 */
fun versionSwitchedFragment(version: MinecraftVersion, currentImpact: WorldVersionImpact?): String =
    createHTML().li {
        createAlert(
            id = "world-version-updated-success-alert",
            type = AlertType.SUCCESS,
            title = "World version updated",
            message = "This world now plans against Minecraft $version.",
        )
    } + createHTML().div {
        id = VERSION_IMPACT_ID
        hxOutOfBands("true")
    } + createHTML().div { currentVersionGapNotice(currentImpact, outOfBand = true) }
        .removePrefix("<div>").removeSuffix("</div>")

fun DIV.generalSection(data: SettingsPageData) {
    settingsSection(
        id = "general",
        title = "General",
        card = true,
    ) {
        worldGeneralForm(data.world)
        currentVersionGapNotice(data.currentVersionImpact)
        form { worldVersionForm(data.world, data.supportedVersions) }
    }
}
