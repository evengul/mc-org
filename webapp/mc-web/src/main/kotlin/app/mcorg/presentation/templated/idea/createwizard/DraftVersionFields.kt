package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.VERSION_NOTE_PARAM
import app.mcorg.pipeline.idea.form.VERSION_RANGE_PARAM
import app.mcorg.pipeline.idea.form.WORKS_IN_PARAM
import app.mcorg.presentation.templated.dsl.fieldError
import app.mcorg.presentation.templated.dsl.ghostButton
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.InputType
import kotlinx.html.OPTION
import kotlinx.html.SELECT
import kotlinx.html.div
import kotlinx.html.fieldSet
import kotlinx.html.id
import kotlinx.html.input
import kotlinx.html.label
import kotlinx.html.legend
import kotlinx.html.optGroup
import kotlinx.html.option
import kotlinx.html.p
import kotlinx.html.script
import kotlinx.html.select
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.textArea
import kotlinx.html.unsafe

/**
 * The versions before 1.18 that From offers (MCO-454): Seam has no item data for them, so they are
 * a curated list rather than ingested ones, and a design's materials are taken on its author's word.
 */
internal val OLDER_VERSIONS: List<MinecraftVersion.Release> = (17 downTo 12).map { MinecraftVersion.Release(minor = it, patch = 0) }

/** Stands in for a row's index inside `#version-range-template`, replaced when a row is added. */
private const val RANGE_INDEX_TOKEN = "__RANGE__"

/**
 * Works in (MCO-454, boards VA1 to VA3): All versions, or Some versions as one row per range, each
 * as published or with changes, and one note for the design. Neither button is pressed on a new
 * design, so "not chosen" stays apart from "All versions" (MCO-640).
 *
 * The rows are always in the form and only shown while Some versions is pressed, so switching back
 * and forth keeps them. Only "some" reads them ([app.mcorg.pipeline.idea.form.parseDesignVersions]).
 */
fun FlowContent.draftVersionFields(
    data: DesignFormData,
    supportedVersions: List<MinecraftVersion.Release>,
    messages: FieldMessages = emptyMap(),
) {
    val versions = data.versions
    val known = supportedVersions.sortedWith(DesignVersions.versionOrder.reversed())
    val ranges = (versions as? DesignVersions.Some)?.ranges?.takeIf { it.isNotEmpty() } ?: listOf(VersionSpan())

    fieldSet("form-group design-category design-works-in") {
        id = "draft-works-in"
        legend("form-label") { +"Works in" }
        div("design-category__options") {
            worksInOption("all", "All versions", checked = versions == DesignVersions.All)
            worksInOption("some", "Some versions", checked = versions is DesignVersions.Some)
        }
        fieldError(WORKS_IN_PARAM)

        div("version-ranges") {
            div("version-ranges__rows") {
                id = "version-range-rows"
                ranges.forEachIndexed { index, span -> versionRangeRow(index.toString(), span, known, removable = index > 0, messages) }
            }
            p("form-help-text") {
                +"Seam checks materials against ${known.lastOrNull()?.shortName() ?: "1.18"} and later. Before that, it takes your word."
            }

            // Server-rendered, so a new row's selects are the real ones (as #production-mode-template).
            // Raw <template> because kotlinx.html only offers `template` on PhrasingContent.
            unsafe {
                raw(
                    "<template id=\"version-range-template\">" +
                        createHTML().div { versionRangeRow(RANGE_INDEX_TOKEN, VersionSpan(), known, removable = true) } +
                        "</template>"
                )
            }
            ghostButton(classes = "version-ranges__add") {
                type = ButtonType.button
                attributes["onclick"] = "addVersionRange()"
                +"+ Add a range"
            }

            div("version-ranges__note") {
                label("form-label") {
                    htmlFor = "draft-version-note"
                    +"What changes between versions"
                }
                textArea(classes = "form-control") {
                    id = "draft-version-note"
                    name = VERSION_NOTE_PARAM
                    rows = "3"
                    maxLength = "2000"
                    +((versions as? DesignVersions.Some)?.note.orEmpty())
                }
                p("form-help-text") { +"Shown under the versions on the design's page and in the import review." }
            }
        }
    }

    script { unsafe { raw(VERSION_RANGE_SCRIPT) } }
}

private fun FlowContent.worksInOption(value: String, text: String, checked: Boolean) {
    label("design-category__option") {
        input(type = InputType.radio, name = WORKS_IN_PARAM) {
            this.value = value
            this.checked = checked
        }
        span { +text }
    }
}

/** One range: From, "to", Up to, then As published or With changes, and Remove after the first. */
private fun FlowContent.versionRangeRow(
    index: String,
    span: VersionSpan,
    known: List<MinecraftVersion.Release>,
    removable: Boolean,
    messages: FieldMessages = emptyMap(),
) {
    val field = "$VERSION_RANGE_PARAM[$index]"
    div("version-range") {
        attributes["data-range-index"] = index
        div("version-range__bounds") {
            label("version-range__bound") {
                span("form-label") { +"From" }
                select("form-control") {
                    name = "$field[from]"
                    // A row stored before MCO-454 may be "up to" only; it keeps saying so.
                    option {
                        value = ""
                        selected = span.from == null
                        +"Choose a version"
                    }
                    versionOptions(span.from, known, groups = true)
                }
            }
            span("version-range__to") { +"to" }
            label("version-range__bound") {
                span("form-label") { +"Up to" }
                select("form-control") {
                    name = "$field[to]"
                    option {
                        value = ""
                        selected = span.to == null
                        +"The latest"
                    }
                    versionOptions(span.to, known, groups = false)
                }
            }
        }
        fieldError("$field[from]", messages["$field[from]"])
        fieldError("$field[to]", messages["$field[to]"])
        div("version-range__foot") {
            div("design-category__options") {
                label("design-category__option") {
                    input(type = InputType.radio, name = "$field[changes]") {
                        value = "published"
                        checked = !span.withChanges
                    }
                    span { +"As published" }
                }
                label("design-category__option") {
                    input(type = InputType.radio, name = "$field[changes]") {
                        value = "changes"
                        checked = span.withChanges
                    }
                    span { +"With changes" }
                }
            }
            if (removable) {
                ghostButton(small = true, classes = "version-range__remove") {
                    type = ButtonType.button
                    attributes["onclick"] = "removeVersionRange(this)"
                    +"Remove"
                }
            }
        }
    }
}

/**
 * The versions Seam has ingested, newest first; for From, the curated older ones follow in a group
 * of their own (board VA2). A stored version neither list holds is kept as an option, so editing a
 * design never changes a range its author did not touch.
 */
private fun SELECT.versionOptions(selected: MinecraftVersion?, known: List<MinecraftVersion.Release>, groups: Boolean) {
    if (selected != null && (known + OLDER_VERSIONS).none { it == selected }) {
        option {
            value = selected.toString()
            this.selected = true
            +selected.shortName()
        }
    }
    if (!groups) {
        (known + OLDER_VERSIONS).forEach { version -> option { fill(version, selected) } }
        return
    }
    optGroup("Seam knows its items") { known.forEach { version -> option { fill(version, selected) } } }
    optGroup("Older, items not checked") { OLDER_VERSIONS.forEach { version -> option { fill(version, selected) } } }
}

private fun OPTION.fill(version: MinecraftVersion.Release, selected: MinecraftVersion?) {
    value = version.toString()
    this.selected = version == selected
    +version.shortName()
}

/** "1.21" rather than "1.21.0", as versions are written everywhere else a player reads them. */
private fun MinecraftVersion.shortName(): String = toString().removeSuffix(".0")

/** Adds a row from the template at the next free index, and takes one away. */
private val VERSION_RANGE_SCRIPT = """
    function addVersionRange() {
        const rows = document.getElementById('version-range-rows');
        const template = document.getElementById('version-range-template');
        if (!rows || !template) return;
        const used = Array.from(rows.querySelectorAll('[data-range-index]')).map(function (r) { return parseInt(r.dataset.rangeIndex, 10) || 0; });
        const next = used.length ? Math.max.apply(null, used) + 1 : 0;
        const holder = document.createElement('div');
        holder.innerHTML = template.innerHTML.split('$RANGE_INDEX_TOKEN').join(String(next));
        const row = holder.querySelector('.version-range');
        if (row) rows.appendChild(row);
    }
    function removeVersionRange(button) {
        const row = button.closest('.version-range');
        if (row) row.remove();
    }
""".trimIndent()
