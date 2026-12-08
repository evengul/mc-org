package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.domain.model.idea.schema.CategoryValue
import app.mcorg.pipeline.idea.images.DesignImage
import app.mcorg.pipeline.idea.schematics.DesignFormFile
import app.mcorg.pipeline.idea.schematics.SOURCE_PARAM
import kotlinx.html.hr
import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.SHARING_PARAM
import app.mcorg.presentation.templated.idea.itemDisplayName
import app.mcorg.pipeline.idea.validators.CreditAnswer
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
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
import kotlinx.html.script
import kotlinx.html.span
import kotlinx.html.stream.createHTML
import kotlinx.html.summary
import kotlinx.html.unsafe

/**
 * What the form is for: a new design ([ideaId] null) or an existing one, and what it shows.
 */
data class DesignForm(
    val ideaId: Int?,
    val data: DesignFormData,
    /** The design's images, headpiece first (MCO-645). Always empty for a new design. */
    val images: List<DesignImage> = emptyList(),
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
            pageHeading(title = title)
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
        draftNameField(data, messages)
        draftCategorySelect(data, messages)
        draftItemRequirementFields(data, itemNames, form.materials)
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
        optionalSection("Versions and credit", versionsAndCreditSummary(data), open = refused(*VERSIONS_AND_CREDIT_PARAMS.toTypedArray()) || sharingRefused) {
            draftVersionFields(data, supportedVersions)
            hr("idea-form__rule")
            draftAuthorFields(data, defaultAuthorName)
            designSourceField(form.sourceUrl)
        }

        div("idea-form__actions") {
            // One Save (MCO-640): a design that is not finished is a private one, so there is no
            // second, lesser save to keep it somewhere else.
            primaryButton(classes = "idea-form__save") {
                type = ButtonType.submit
                +"Save"
            }
            // What sharing will need, as a sentence, never an error (board F4).
            // Source is needed unless it is credited "I did" (MCO-455).
            val needsSource = form.sourceUrl.isNullOrBlank() && creditAnswerFor(data.author, defaultAuthorName) != CreditAnswer.SELF
            p("form-help-text") { +saveHint(data, needsSource) }
            // Using more than it makes never stops a save (MCO-640's rule); sharing will ask (U1).
            usesMoreHint(data, itemNames)?.let { p("form-help-text") { +it } }
        }

        // One definition for every item-search combo in this form — requirements and one per
        // production mode. Emitted here rather than by either field group because `/items/search`
        // hardcodes `selectSearchedItem` as a global, and whichever group rendered last would
        // otherwise define the winner (MCO-417).
        script {
            unsafe { raw(draftItemSearchScript() + "\n" + materialsScript()) }
        }
    }
}

/**
 * "What it makes and uses" (boards F2, U1). Its own function so the next issues that grow it
 * (MCO-454, MCO-484: duping) add their rows here without touching the form's frame.
 */
private fun FlowContent.whatItMakesSection(data: DesignFormData, itemNames: Map<String, String>, open: Boolean) {
    optionalSection("What it makes and uses", whatItMakesSummary(data.productionModes.orEmpty(), itemNames), open = open) {
        draftProductionFields(data, itemNames)
    }
}

/**
 * "About it" (board F7): the image first, then description, difficulty, and the category's own
 * fields, whose last is the reference links. Its own function for the same reason as
 * [whatItMakesSection].
 */
private fun FlowContent.aboutItSection(form: DesignForm, messages: FieldMessages, open: Boolean) {
    optionalSection("About it", aboutItSummary(form), open = open) {
        designImageFields(form.ideaId, form.images)
        draftDescriptionField(form.data, messages)
        draftDifficultyField(form.data, messages)
        draftCategorySchemaFields(form.data)
    }
}

/** What "About it" holds, readable while it is collapsed: "1 image · 1 link", or what it asks for. */
internal fun aboutItSummary(form: DesignForm): String {
    val data = form.data
    val links = (data.categoryData?.get("references") as? CategoryValue.MultiSelectValue)
        ?.values?.count { it.isNotBlank() } ?: 0
    val parts = listOfNotNull(
        form.images.size.takeIf { it > 0 }?.let { if (it == 1) "1 image" else "$it images" },
        "description".takeIf { !data.description.isNullOrBlank() },
        "difficulty".takeIf { data.difficulty != null },
        links.takeIf { it > 0 }?.let { if (it == 1) "1 link" else "$it links" },
    )
    return if (parts.isEmpty()) "Image, description, difficulty, links" else parts.joinToString(" · ").replaceFirstChar { it.uppercase() }
}

/**
 * The hint under Save (boards F1, F4, F6): a new design is private until shared, and once something
 * sharing needs is missing, which, in words.
 */
internal fun saveHint(data: DesignFormData, needsSource: Boolean = false): String {
    val missing = listOfNotNull(
        "the versions it was built for".takeIf { data.versionRange == null },
        "who made it, or that you don't know".takeIf { data.author == null },
        "a link to where it came from".takeIf { needsSource },
    )
    return if (missing.isEmpty()) "A saved design is private until you share it."
    else "To share it later, it needs ${missing.dropLast(1).joinToString(", ").let { if (it.isEmpty()) "" else "$it and " }}${missing.last()}."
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
    block: FlowContent.() -> Unit,
) {
    details("idea-form__section") {
        if (open) attributes["open"] = ""
        summary("idea-form__section-summary") {
            h2("idea-form__section-title") { +title }
            span("idea-form__section-hint") { +hint }
        }
        div("idea-form__section-body") { block() }
    }
}

private val VERSIONS_AND_CREDIT_PARAMS =
    setOf(CreditAnswer.PARAM, CreditAnswer.NAMES_PARAM, "versionRangeType", "versionFrom", "versionTo", SOURCE_PARAM)

/**
 * What the "Versions and credit" section holds, readable while it is collapsed (boards F1, F2, F6):
 * "1.21 and later · author unknown", or "All versions · credit not set" on a new design. A credit
 * nobody has given is said to be unset, never guessed (MCO-453, MCO-640).
 */
internal fun versionsAndCreditSummary(data: DesignFormData): String =
    (data.versionRange ?: MinecraftVersionRange.Unbounded).summaryText() + " · " +
        (data.author?.creditPhrase() ?: "credit not set")

private fun MinecraftVersionRange.summaryText(): String = when (this) {
    MinecraftVersionRange.Unbounded -> "All versions"
    is MinecraftVersionRange.LowerBounded -> "${from.short()} and later"
    is MinecraftVersionRange.UpperBounded -> "${to.short()} and earlier"
    is MinecraftVersionRange.Bounded -> "${from.short()} to ${to.short()}"
}

/** "1.21" rather than "1.21.0", as versions are written everywhere else a player reads them. */
private fun MinecraftVersion.short(): String = toString().removeSuffix(".0")
