package app.mcorg.presentation.templated.idea.createwizard

import app.mcorg.presentation.templated.dsl.pageHeading
import app.mcorg.presentation.templated.dsl.primaryButton
import app.mcorg.presentation.templated.dsl.ghostButton
import app.mcorg.domain.model.idea.IdeaDraft
import app.mcorg.domain.model.minecraft.MinecraftVersion
import app.mcorg.domain.model.user.TokenProfile
import app.mcorg.pipeline.failure.ValidationFailure
import app.mcorg.pipeline.idea.draft.name
import app.mcorg.pipeline.idea.draft.DraftData
import app.mcorg.pipeline.idea.validators.CreditAnswer
import app.mcorg.domain.model.minecraft.MinecraftVersionRange
import app.mcorg.presentation.templated.idea.creditPhrase
import kotlinx.serialization.json.Json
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
 * The single-page create form (MCO-310).
 *
 * Replaces a six-stage wizard in which three stages were pass-throughs: Author was one field that
 * we can usually fill in ourselves, Version was one pre-defaulted dropdown, and Items validated
 * nothing at all. Only name, description, difficulty and category are actually required, so those
 * are the only things visible up front — everything else is optional detail behind a disclosure.
 *
 * Submitting produces a *private* idea (MCO-291), which is why nothing here says "publish".
 */
fun draftFormPage(
    user: TokenProfile,
    draft: IdeaDraft,
    supportedVersions: List<MinecraftVersion.Release>,
    /** Catalog names for the draft's item ids, so its rows read as names (MCO-445). */
    itemNames: Map<String, String>,
    errors: List<ValidationFailure> = emptyList(),
): String = pageShell(
    pageTitle = "New design",
    user = user,
) {
    appHeader(
        user = user,
        back = HeaderBack("/designs/create", "My drafts"),
        breadcrumbBlock = {
            link("Designs", "/designs").link("My drafts", "/designs/create").current(draft.name ?: "New design")
        }
    )
    main {
        container {
            pageHeading(title = draft.name ?: "New design")
            div("idea-form-head") {
                p("idea-form__subtitle") {
                    +"A name and a category are all you need. Everything else is optional, and it stays private until you share it with the community."
                }
            }
            div {
                id = DRAFT_FORM_ID
                draftFormContent(draft, supportedVersions, itemNames, errors, user.minecraftUsername)
            }
        }
    }
}

/** The form on its own, for re-rendering in place when validation fails. */
fun draftFormFragment(
    draft: IdeaDraft,
    supportedVersions: List<MinecraftVersion.Release>,
    itemNames: Map<String, String>,
    errors: List<ValidationFailure>,
    defaultAuthorName: String,
): String = createHTML().div {
    id = DRAFT_FORM_ID
    draftFormContent(draft, supportedVersions, itemNames, errors, defaultAuthorName)
}

const val DRAFT_FORM_ID = "idea-form"

private fun FlowContent.draftFormContent(
    draft: IdeaDraft,
    supportedVersions: List<MinecraftVersion.Release>,
    itemNames: Map<String, String>,
    errors: List<ValidationFailure>,
    defaultAuthorName: String,
) {
    form {
        encType = FormEncType.applicationXWwwFormUrlEncoded
        hxPost("/designs/drafts/${draft.id}/publish")
        hxTarget("#$DRAFT_FORM_ID")
        hxSwap("outerHTML")

        if (errors.isNotEmpty()) {
            div("callout callout--error") {
                div("callout__body") {
                    // The state in words: without its stripe and glyph (MCO-659) the box would
                    // otherwise read as a note, not a failed save.
                    span("callout__lead") { +"Couldn't save the draft." }
                    errors.forEach { error -> p { +error.userMessage() } }
                }
            }
        }

        div("idea-form__required") {
            draftBasicInfoFields(draft)
            draftCategorySelect(draft)
        }

        optionalSection("Design details", "Specs, and where the design came from") {
            draftCategorySchemaFields(draft)
        }

        // "Materials" alone stopped covering this section when production moved in (MCO-412):
        // it now holds both what the design consumes and what it makes.
        optionalSection("Materials and output", "What it takes to build and what it produces — or drop in a .litematic") {
            draftItemRequirementFields(draft, itemNames)
            draftProductionFields(draft, itemNames)
        }

        // Opened when its answer is what stopped the save, so the message is not left inside a
        // closed section (MCO-453).
        val creditRefused = errors.any { it.parameterName in CREDIT_PARAMS }
        optionalSection("Versions and credit", versionsAndCreditSummary(draft), open = creditRefused) {
            draftVersionFields(draft, supportedVersions)
            draftAuthorFields(draft, defaultAuthorName)
        }

        div("idea-form__actions") {
            primaryButton {
                type = ButtonType.submit
                +"Save design"
            }
            // Posts the same fields to a route that skips validation, so "later" actually keeps
            // what you typed instead of quietly dropping it on the way out.
            ghostButton {
                type = ButtonType.button
                hxPost("/designs/drafts/${draft.id}/save")
                +"Save for later"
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

private val CREDIT_PARAMS = setOf(CreditAnswer.PARAM, CreditAnswer.NAMES_PARAM)

private val summaryJson = Json { ignoreUnknownKeys = true; isLenient = true }

/**
 * What the "Versions and credit" section holds, readable while it is collapsed: "1.21 and later ·
 * author unknown". A credit nobody has answered yet is left out rather than guessed (MCO-453).
 */
internal fun versionsAndCreditSummary(draft: IdeaDraft): String {
    val data = runCatching { summaryJson.decodeFromString(DraftData.serializer(), draft.data) }.getOrDefault(DraftData())
    return listOfNotNull(
        (data.versionRange ?: MinecraftVersionRange.Unbounded).summaryText(),
        data.author?.creditPhrase(),
    ).joinToString(" · ")
}

private fun MinecraftVersionRange.summaryText(): String = when (this) {
    MinecraftVersionRange.Unbounded -> "All versions"
    is MinecraftVersionRange.LowerBounded -> "${from.short()} and later"
    is MinecraftVersionRange.UpperBounded -> "${to.short()} and earlier"
    is MinecraftVersionRange.Bounded -> "${from.short()} to ${to.short()}"
}

/** "1.21" rather than "1.21.0", as versions are written everywhere else a player reads them. */
private fun MinecraftVersion.short(): String = toString().removeSuffix(".0")
