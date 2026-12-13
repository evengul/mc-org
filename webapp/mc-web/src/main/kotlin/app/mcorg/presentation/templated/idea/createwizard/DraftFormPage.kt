package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.pipeline.idea.images.DesignImage
import app.mcorg.pipeline.idea.schematics.DesignFormFile
import app.mcorg.pipeline.idea.schematics.SOURCE_PARAM
import app.mcorg.pipeline.idea.source.DesignSource
import app.mcorg.pipeline.idea.source.DesignSources
import kotlinx.html.hiddenInput
import kotlinx.html.hr
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.form.DESIGN_CREDIT_PARAM
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.SHARING_PARAM
import app.mcorg.presentation.templated.idea.itemDisplayName
import app.mcorg.pipeline.idea.validators.CreditAnswer
import app.mcorg.domain.idea.firstOverlap
import app.mcorg.domain.idea.hasWithChanges
import app.mcorg.domain.idea.noteOrNull
import app.mcorg.domain.model.idea.DesignVersions
import app.mcorg.domain.model.idea.VersionSpan
import app.mcorg.pipeline.idea.form.VERSION_NOTE_PARAM
import app.mcorg.pipeline.idea.form.VERSION_RANGE_PARAM
import app.mcorg.pipeline.idea.form.WORKS_IN_PARAM
import app.mcorg.presentation.templated.idea.dupesPhrase
import app.mcorg.presentation.templated.idea.short
import app.mcorg.presentation.templated.idea.creditPhrase
import app.mcorg.pipeline.failure.userMessage
import app.mcorg.presentation.hxPost
import app.mcorg.presentation.hxSwap
import app.mcorg.presentation.hxTarget
import app.mcorg.presentation.templated.dsl.HeaderBack
import app.mcorg.presentation.templated.dsl.appHeader
import app.mcorg.presentation.templated.dsl.container
import app.mcorg.presentation.templated.dsl.pageShell
import kotlinx.html.ButtonType
import kotlinx.html.FlowContent
import kotlinx.html.FormEncType
import kotlinx.html.a
import kotlinx.html.button
import kotlinx.html.details
import kotlinx.html.div
import kotlinx.html.form
import kotlinx.html.h1
import kotlinx.html.h2
import kotlinx.html.id
import kotlinx.html.main
import kotlinx.html.p
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.summary

/**
 * What the form is for: a new design ([ideaId] null) or an existing one, and what it shows.
 */
data class DesignForm(
    val ideaId: Int?,
    val data: DesignFormData,
    /** The design's images, headpiece first (MCO-645). Always empty for a new design. */
    val images: List<DesignImage> = emptyList(),
    /** The design's stored ways, which an image can be tied to (MCO-843). */
    val imageWays: List<String> = emptyList(),
    /** The Materials summary for [data]'s list as it stands. */
    val materials: MaterialsSummary = MaterialsSummary.EMPTY,
    /** Opens "About it" on arrival: the form was reached through "Save and add images". */
    val openImages: Boolean = false,
    /** The .litematic files the design keeps (MCO-455): saved ones, and any dropped since. */
    val files: List<DesignFormFile> = emptyList(),
    /** The design's Source link (MCO-455), as saved or as posted. */
    val sourceUrl: String? = null,
    /** The maker offers the file at [sourceUrl], so the design keeps no file. */
    val filesAtSource: Boolean = false,
    /** The post at [sourceUrl] also offers a world download (MCO-838). */
    val worldDownloadAtSource: Boolean = false,
    /** Each way to build it's Materials summary, by its index, once Materials is by way (MCO-804). */
    val wayMaterials: Map<Int, MaterialsSummary> = emptyMap(),
    /** The preview image a source gave, copied at the first save (MCO-845). */
    val sourceImageUrl: String? = null,
    /** What the form says after a pick or a pasted link (MCO-845). */
    val sourceNotice: SourceNotice? = null,
    /** The library whose search a new design's form shows (MCO-884); none until the player asks. */
    val library: DesignSource? = null,
    /** The player just opened [library], so its search takes the cursor. */
    val focusLibrary: Boolean = false,
) {
    /** Where Save posts: one route for a new design, the design's own for an existing one. */
    val action: String get() = if (ideaId == null) "/designs/create" else "/designs/$ideaId/edit"
}

/**
 * The single-page design form (MCO-310), for a new design and for editing one (MCO-640).
 *
 * Only a name and a category are needed to save, so those are the only things visible up front —
 * everything else is optional detail behind a disclosure. A new design is saved *private*
 * (MCO-291); sharing is a separate step on the design's page, which says what it still needs.
 */
fun designFormPage(
    user: TokenProfile,
    form: DesignForm,
    supportedVersions: List<MinecraftVersion.Release>,
    /** Catalog names for the form's item ids, so its rows read as names (MCO-445). */
    itemNames: Map<String, String>,
    errors: List<ValidationFailure> = emptyList(),
): String = pageShell(
    pageTitle = form.data.name?.let { "Edit $it" }?.takeIf { form.ideaId != null } ?: "New design",
    user = user,
) {
    val title = form.data.name ?: "New design"
    // Back to the design being edited, or to the library for a new one.
    val back = form.ideaId?.let { HeaderBack("/designs/$it", title) } ?: HeaderBack("/designs", "Designs")
    appHeader(
        user = user,
        back = back,
        breadcrumbBlock = {
            val designs = link("Designs", "/designs")
            if (form.ideaId == null) designs.current("New design")
            else designs.link(title, "/designs/${form.ideaId}").current("Edit")
        }
    )
    main {
        container {
            // The design's name, or "New design", and no lead (MCO-721, board F1).
            // A new design offers the libraries on its title line until one is open (MCO-884, C1).
            pageHeading(
                title = title,
                actions = if (form.ideaId == null && form.library == null) ({ designLibraryButton() }) else null,
            )
            div {
                id = DESIGN_FORM_ID
                designFormContent(form, supportedVersions, itemNames, errors, user.minecraftUsername)
            }
        }
    }
}

/** The form on its own, for re-rendering in place when validation fails. */
fun designFormFragment(
    form: DesignForm,
    supportedVersions: List<MinecraftVersion.Release>,
    itemNames: Map<String, String>,
    errors: List<ValidationFailure>,
    defaultAuthorName: String,
): String = createHTML().div {
    id = DESIGN_FORM_ID
    designFormContent(form, supportedVersions, itemNames, errors, defaultAuthorName)
}

const val DESIGN_FORM_ID = "idea-form"

private fun FlowContent.designFormContent(
    form: DesignForm,
    supportedVersions: List<MinecraftVersion.Release>,
    itemNames: Map<String, String>,
    errors: List<ValidationFailure>,
    defaultAuthorName: String,
) {
    val data = form.data
    // Outside the form, so Enter in the search never saves the design. A new design only, and only
    // once the player opened a library (MCO-884): an existing one is filled from a pasted Source link.
    val library = form.library?.takeIf { form.ideaId == null }
    library?.let { designSourceSearch(it, focus = form.focusLibrary) }
    form.sourceNotice?.let { sourceNotice(it) }
    form(classes = "idea-form") {
        encType = FormEncType.applicationXWwwFormUrlEncoded
        hxPost(form.action)
        hxTarget("#$DESIGN_FORM_ID")
        hxSwap("outerHTML")

        val messages: FieldMessages = errors.associate { it.parameterName to it.designFormMessage().atField }

        if (errors.isNotEmpty()) {
            // Words carry the state: no stripe, no glyph (MCO-659). Each reason links to its field.
            div("callout callout--error") {
                attributes["role"] = "alert"
                div("callout__body") {
                    span("callout__lead") { +"Couldn't save." }
                    errors.forEach { error ->
                        p { a(href = "#${designFormAnchor(error.parameterName)}") { +error.designFormMessage().inCallout } }
                    }
                }
            }
        }

        // Always visible: the two answers a save needs, and the fast path for everything else.
        sourceImageField(form.sourceImageUrl)
        library?.let { hiddenInput(name = DESIGN_LIBRARY_PARAM) { value = it.name } }
        draftNameField(data, messages)
        draftCategorySelect(data, messages)
        designMaterialsField(form, itemNames)
        designFileFields(data, form.files, form.filesAtSource)

        // A section opens itself when an answer in it is what stopped the save, so the fix is not
        // left inside a closed section (MCO-453).
        fun refused(vararg prefixes: String) = errors.any { e -> prefixes.any { e.parameterName.startsWith(it) } }
        // A shared design refused for what sharing needs (MCO-640) opens the sections those answers live in.
        val sharingRefused = errors.any { it.parameterName == SHARING_PARAM }

        whatItMakesSection(
            data, itemNames,
            // Also when a shared design was refused for using more than it makes (MCO-452): the
            // two rates to check are in here.
            open = refused("productionMode", "productionRate", "productionUse") ||
                (sharingRefused && data.itemUsedFasterThanMade != null),
        )
        aboutItSection(form, messages, open = form.openImages || refused("description", "difficulty", "categoryData"))
        optionalSection("Versions and credit", versionsAndCreditSummary(data), open = refused(*VERSIONS_AND_CREDIT_PARAMS.toTypedArray()) || sharingRefused || form.sourceNotice != null) {
            draftVersionFields(data, supportedVersions, messages)
            hr("idea-form__rule")
            draftAuthorFields(data, defaultAuthorName)
            draftCreditFields(data.credits.orEmpty(), messages)
            designSourceField(form.sourceUrl, form.worldDownloadAtSource, sourceFillUrl(form.action))
        }

        div("idea-form__actions") {
            // One Save (MCO-640): a design that is not finished is a private one, so there is no
            // second, lesser save to keep it somewhere else.
            primaryButton(classes = "idea-form__save") {
                type = ButtonType.submit
                +"Save"
            }
            saveHints(data, form.sourceUrl, defaultAuthorName, itemNames)
        }
    }
}

/** Materials: one list, or once the design is built more than one way, a row per way (MCO-804). */
internal fun FlowContent.designMaterialsField(form: DesignForm, itemNames: Map<String, String>) {
    if (form.data.materialsByWay) designWayMaterialsField(form.data, itemNames, form.wayMaterials, form.files)
    else draftItemRequirementFields(
        form.data, itemNames, form.materials, form.files,
        fileAt = form.sourceUrl?.let { url -> DesignSources.forUrl(url)?.let { it.name to url } }?.takeIf { form.filesAtSource },
    )
}

const val DESIGN_SAVE_HINTS_ID = "design-save-hints"

/**
 * The sentences under Save. Its own block so adding a way to build it can send it again: the
 * unnamed ways' sentence (board WA4) appears with the second way.
 */
internal fun FlowContent.saveHints(data: DesignFormData, sourceUrl: String?, defaultAuthorName: String, itemNames: Map<String, String>) {
    div("design-save-hints") {
        id = DESIGN_SAVE_HINTS_ID
        // What sharing will need, as a sentence, never an error (board F4).
        // Source is needed unless it is credited "I did" (MCO-455).
        val needsSource = sourceUrl.isNullOrBlank() && creditAnswerFor(data.author, defaultAuthorName) != CreditAnswer.SELF
        p("form-help-text") { +saveHint(data, needsSource) }
        // Using more than it makes never stops a save (MCO-640's rule); sharing will ask (U1).
        usesMoreHint(data, itemNames)?.let { p("form-help-text") { +it } }
    }
}

/**
 * "What it makes and uses" (boards F2, U1). Its own function so the next issues that grow it
 * (MCO-454, MCO-484: duping) add their rows here without touching the form's frame.
 */
private fun FlowContent.whatItMakesSection(data: DesignFormData, itemNames: Map<String, String>, open: Boolean) {
    optionalSection(
        "What it makes and uses",
        whatItMakesSummary(data.productionModes.orEmpty(), itemNames),
        also = whatItMakesAlso(data.productionModes.orEmpty()),
        open = open,
    ) {
        draftProductionFields(data, itemNames)
    }
}

/**
 * "About it" (board F7): the image first, then description, difficulty, and the category's own
 * fields, whose last is the reference links. Its own function for the same reason as
 * [whatItMakesSection].
 */
private fun FlowContent.aboutItSection(form: DesignForm, messages: FieldMessages, open: Boolean) {
    optionalSection("About it", aboutItSummary(form), also = aboutItAlso(form), open = open) {
        designImageFields(form.ideaId, form.images, form.imageWays)
        draftDescriptionField(form.data, messages)
        draftDupingFields(form.data)
        draftDifficultyField(form.data, messages)
        draftCategorySchemaFields(form.data)
    }
}

/** What "About it" holds, readable while it is collapsed: "1 image · 1 link", or what it asks for. */
internal fun aboutItSummary(form: DesignForm): String {
    val parts = aboutItParts(form).mapNotNull { it.filled }
    return if (parts.isEmpty()) "Image, description, duping, difficulty, links" else parts.joinToString(" · ").replaceFirstChar { it.uppercase() }
}

/**
 * What "About it" can still hold, once something in it is filled: "Also: image, description,
 * duping". Without it, a section with a link in it no longer says it is where duping is set, and
 * a world's suggestions read that answer (owner, 2026-12-08). Empty while the summary itself
 * names every field, and once every field is answered.
 */
internal fun aboutItAlso(form: DesignForm): List<String> {
    val parts = aboutItParts(form)
    if (parts.all { it.filled == null }) return emptyList()
    return parts.filter { it.filled == null }.map { it.name }
}

/** One field of "About it": its name, and what the summary says about it once it has an answer. */
private data class SummaryPart(val name: String, val filled: String?)

private fun aboutItParts(form: DesignForm): List<SummaryPart> {
    val data = form.data
    val links = (data.categoryData?.get("references") as? CategoryValue.MultiSelectValue)
        ?.values?.count { it.isNotBlank() } ?: 0
    return listOf(
        SummaryPart("image", form.images.size.takeIf { it > 0 }?.let { if (it == 1) "1 image" else "$it images" }),
        SummaryPart("description", "description".takeIf { !data.description.isNullOrBlank() }),
        // Unticked is an answer ("it doesn't dupe"), but not one the summary can show without
        // printing it on every design, so it is listed as something the section holds.
        SummaryPart("duping", dupesPhrase(data.dupesTnt, data.dupesBlocks)?.let { "dupes $it" }),
        SummaryPart("difficulty", "difficulty".takeIf { data.difficulty != null }),
        SummaryPart("links", links.takeIf { it > 0 }?.let { if (it == 1) "1 link" else "$it links" }),
    )
}

/**
 * The hint under Save (boards F1, F4, F6): a new design is private until shared, and once something
 * sharing needs is missing, which, in words.
 */
internal fun saveHint(data: DesignFormData, needsSource: Boolean = false): String {
    val versions = data.versions
    val missing = listOfNotNull(
        "the versions it was built for".takeIf { versions == null },
        "a note on what changes between versions".takeIf { versions != null && versions.hasWithChanges && versions.noteOrNull() == null },
        "who made it, or that you don't know".takeIf { data.author == null },
        "a link to where it came from".takeIf { needsSource },
    )
    // Its own sentence, since it has to say which two (MCO-454, board VA3).
    val overlap = versions?.firstOverlap()?.let { (earlier, later) ->
        "To share it later, its ranges can't overlap: ${later.rangeWords()} starts inside ${earlier.rangeWords()}."
    }
    val needs = if (missing.isEmpty()) null
        else "To share it later, it needs ${missing.dropLast(1).joinToString(", ").let { if (it.isEmpty()) "" else "$it and " }}${missing.last()}."
    // Board WA4's sentence: what the unnamed ways are saved as, and that sharing wants real names.
    val unnamed = data.unnamedWays.takeIf { it.isNotEmpty() }?.let { names ->
        val saved = if (names.size == 1) "An unnamed way saves as ${names.single()}."
            else "Unnamed ways save as ${names.dropLast(1).joinToString(", ")} and ${names.last()}."
        "$saved To share it, each way needs a name."
    }
    return listOfNotNull(unnamed, overlap, needs).joinToString(" ").ifEmpty { "A saved design is private until you share it." }
}

/** "1.21.3 to the latest", "1.17 to 1.21.4", "up to 1.19": a range as the overlap sentence names it. */
private fun VersionSpan.rangeWords(): String {
    val from = from
    val to = to
    return when {
        from != null && to != null -> if (from == to) from.short() else "${from.short()} to ${to.short()}"
        from != null -> "${from.short()} to the latest"
        to != null -> "up to ${to.short()}"
        else -> "every version"
    }
}

/**
 * Board U1's sentence under Save: "To share it later, it can't use more Bone Meal than it makes.
 * Check the two rates." Null when no mode uses more of an item than it makes.
 */
internal fun usesMoreHint(data: DesignFormData, itemNames: Map<String, String>): String? =
    data.itemUsedFasterThanMade?.let { itemId ->
        "To share it later, it can't use more ${itemDisplayName(itemId, itemNames[itemId])} than it makes. Check the two rates."
    }

/**
 * A collapsed `<details>` block. Native disclosure rather than scripted accordions: it keeps the
 * fields in the form (so they still post) and stays keyboard- and search-accessible for free.
 */
private fun FlowContent.optionalSection(
    title: String,
    hint: String,
    open: Boolean = false,
    /** What the section holds that [hint] doesn't mention: "Also: image, duping". */
    also: List<String> = emptyList(),
    block: FlowContent.() -> Unit,
) {
    details("idea-form__section") {
        if (open) attributes["open"] = ""
        summary("idea-form__section-summary") {
            h2("idea-form__section-title") { +title }
            span("idea-form__section-hint") { +hint }
            if (also.isNotEmpty()) span("idea-form__section-also") { +"Also: ${also.joinToString(", ")}" }
        }
        div("idea-form__section-body") { block() }
    }
}

private val VERSIONS_AND_CREDIT_PARAMS =
    setOf(CreditAnswer.PARAM, CreditAnswer.NAMES_PARAM, WORKS_IN_PARAM, VERSION_RANGE_PARAM, VERSION_NOTE_PARAM, SOURCE_PARAM, DESIGN_CREDIT_PARAM)

/**
 * What the "Versions and credit" section holds, readable while it is collapsed (boards F1, F2, F6,
 * VA1, VA2): "1.21+, 1.13–1.20.6 with changes · author unknown", or "Versions not chosen · credit
 * not set" on a new design. Neither is guessed (MCO-453, MCO-640).
 */
internal fun versionsAndCreditSummary(data: DesignFormData): String {
    val versions = when (val v = data.versions) {
        null -> "Versions not chosen"
        DesignVersions.All -> "All versions"
        is DesignVersions.Some -> v.short()
    }
    val credits = data.credits.orEmpty().size.takeIf { it > 0 }?.let { if (it == 1) " · 1 credit" else " · $it credits" }.orEmpty()
    return versions + " · " + (data.author?.creditPhrase() ?: "credit not set") + credits
}
