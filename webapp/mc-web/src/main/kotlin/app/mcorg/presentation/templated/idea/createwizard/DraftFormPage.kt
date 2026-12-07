package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.form.DesignFormData
import app.mcorg.pipeline.idea.form.SHARING_PARAM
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
data class DesignForm(val ideaId: Int?, val data: DesignFormData) {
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
            pageHeading(title = if (form.ideaId == null) "New design" else "Edit $title")
            div("idea-form-head") {
                p("idea-form__subtitle") {
                    +"A name and a category are all you need. Everything else is optional, and it stays private until you share it with the community."
                }
            }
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
    form {
        encType = FormEncType.applicationXWwwFormUrlEncoded
        hxPost(form.action)
        hxTarget("#$DESIGN_FORM_ID")
        hxSwap("outerHTML")

        if (errors.isNotEmpty()) {
            div("callout callout--error") {
                div("callout__body") {
                    // The state in words: without its stripe and glyph (MCO-659) the box would
                    // otherwise read as a note, not a failed save.
                    span("callout__lead") { +"Couldn't save the design." }
                    errors.forEach { error -> p { +error.userMessage() } }
                }
            }
        }

        div("idea-form__required") {
            draftBasicInfoFields(data)
            draftCategorySelect(data)
        }

        optionalSection("Design details", "Specs, and where the design came from") {
            draftCategorySchemaFields(data)
        }

        // A section is opened when an answer in it is what stopped the save, so the fix is not left
        // inside a closed section (MCO-453). A shared design refused for what sharing needs
        // (MCO-640) opens both sections those answers live in.
        val sharingRefused = errors.any { it.parameterName == SHARING_PARAM }

        // "Materials" alone stopped covering this section when production moved in (MCO-412):
        // it now holds both what the design consumes and what it makes.
        optionalSection(
            "Materials and output",
            "What it takes to build and what it produces — or drop in a .litematic",
            open = sharingRefused,
        ) {
            draftItemRequirementFields(data, itemNames)
            draftProductionFields(data, itemNames)
        }

        val versionsOrCreditRefused = errors.any { it.parameterName in VERSIONS_AND_CREDIT_PARAMS }
        optionalSection("Versions and credit", versionsAndCreditSummary(data), open = versionsOrCreditRefused || sharingRefused) {
            draftVersionFields(data, supportedVersions)
            draftAuthorFields(data, defaultAuthorName)
        }

        div("idea-form__actions") {
            // One Save (MCO-640): a design that is not finished is a private one, so there is no
            // second, lesser save to keep it somewhere else.
            primaryButton {
                type = ButtonType.submit
                +"Save"
            }
        }

        // One definition for every item-search combo in this form — requirements and one per
        // production mode. Emitted here rather than by either field group because `/items/search`
        // hardcodes `selectSearchedItem` as a global, and whichever group rendered last would
        // otherwise define the winner (MCO-417).
        script {
            unsafe { raw(draftItemSearchScript()) }
        }
    }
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
    setOf(CreditAnswer.PARAM, CreditAnswer.NAMES_PARAM, "versionRangeType", "versionFrom", "versionTo")

/**
 * What the "Versions and credit" section holds, readable while it is collapsed: "1.21 and later ·
 * author unknown". An answer nobody has given yet is left out rather than guessed (MCO-453,
 * MCO-640), and with neither given it says where to give them.
 */
internal fun versionsAndCreditSummary(data: DesignFormData): String =
    listOfNotNull(data.versionRange?.summaryText(), data.author?.creditPhrase())
        .joinToString(" · ")
        .ifEmpty { "Which versions it works in, and who made it" }

private fun MinecraftVersionRange.summaryText(): String = when (this) {
    MinecraftVersionRange.Unbounded -> "All versions"
    is MinecraftVersionRange.LowerBounded -> "${from.short()} and later"
    is MinecraftVersionRange.UpperBounded -> "${to.short()} and earlier"
    is MinecraftVersionRange.Bounded -> "${from.short()} to ${to.short()}"
}

/** "1.21" rather than "1.21.0", as versions are written everywhere else a player reads them. */
private fun MinecraftVersion.short(): String = toString().removeSuffix(".0")
