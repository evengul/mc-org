package app.mcorg.presentation.templated.dsl

import kotlinx.html.A
import kotlinx.html.BUTTON
import kotlinx.html.FlowOrInteractiveOrPhrasingContent
import kotlinx.html.a
import kotlinx.html.button

/**
 * The four button styles (`components/btn.css`). Every `.btn` in the app is drawn through the
 * helpers below, so a new style is a new entry here and a rule there, never a class string at
 * the call site.
 */
enum class ButtonVariant(internal val modifier: String) {
    PRIMARY("btn--primary"),
    SECONDARY("btn--secondary"),
    GHOST("btn--ghost"),
    DANGER("btn--danger"),
}

/**
 * The class list of a button-styled element, for the few that cannot be a `button` or an `a`:
 * the `span` that labels a `summary` toggle, a `summary` itself, a fragment rendered from
 * `createHTML()`, and markup written into a script string.
 *
 * [classes] are the caller's own hooks (`work-row__action`, `plan-tasks-toggle`, …), appended.
 */
fun buttonClasses(variant: ButtonVariant, small: Boolean = false, classes: String? = null): String =
    buildList {
        add("btn")
        add(variant.modifier)
        if (small) add("btn--sm")
        classes?.split(' ')?.filter { it.isNotBlank() }?.let(::addAll)
    }.joinToString(" ")

/**
 * A `button` in one of the four styles. No `type` is set: inside a form a bare button submits,
 * so a button that must not submit says `type = ButtonType.button` in [block], as it would on
 * a raw `button`.
 */
fun FlowOrInteractiveOrPhrasingContent.styledButton(
    variant: ButtonVariant,
    small: Boolean = false,
    classes: String? = null,
    block: BUTTON.() -> Unit,
) = button(classes = buttonClasses(variant, small, classes), block = block)

fun FlowOrInteractiveOrPhrasingContent.primaryButton(small: Boolean = false, classes: String? = null, block: BUTTON.() -> Unit) =
    styledButton(ButtonVariant.PRIMARY, small, classes, block)

fun FlowOrInteractiveOrPhrasingContent.secondaryButton(small: Boolean = false, classes: String? = null, block: BUTTON.() -> Unit) =
    styledButton(ButtonVariant.SECONDARY, small, classes, block)

fun FlowOrInteractiveOrPhrasingContent.ghostButton(small: Boolean = false, classes: String? = null, block: BUTTON.() -> Unit) =
    styledButton(ButtonVariant.GHOST, small, classes, block)

fun FlowOrInteractiveOrPhrasingContent.dangerButton(small: Boolean = false, classes: String? = null, block: BUTTON.() -> Unit) =
    styledButton(ButtonVariant.DANGER, small, classes, block)

/** A link that looks like a button: navigation (`href`), never an action. */
fun FlowOrInteractiveOrPhrasingContent.linkButton(
    variant: ButtonVariant,
    href: String? = null,
    small: Boolean = false,
    classes: String? = null,
    block: A.() -> Unit,
) = a(href = href, classes = buttonClasses(variant, small, classes), block = block)
