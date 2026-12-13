package app.mcorg.presentation.templated.dsl

/**
 * Every page script the app has, served as one deferred file at one content-addressed URL
 * (MCO-547 — the JS half of what MCO-514 did for CSS).
 *
 * The audit behind it found no page running without a script it needed, but found the two
 * neighbours of that: nine files linked by nothing and called from nowhere (deleted), and the one
 * shared-fragment coupling — `/items/search` rendering an inline `selectSearchedItem(this)` —
 * solved by defining that global three times, once per host page. It now lives once, in
 * `item-search.js`, and `ScriptBundleTest` fails if any `window.<name> =` is defined in two files.
 *
 * Templates carry no inline JavaScript (MCO-789): an element names its behaviour with a `data-`
 * attribute, and a file here holds the one delegated listener for it. The shared verbs are in
 * `dom-actions.js`; `ScriptBundleTest` fails on an inline handler, and on a `data-` hook nothing
 * here or in the stylesheets reads.
 *
 * Every file runs on every page, so each must be safe where its markup is absent. The ones here
 * are: they delegate from the document, or look their element up and return when it is missing.
 * Each file is also wrapped in its own IIFE by [wrap], so top-level `const`s in one file cannot
 * collide with another's — a file exposes behaviour by assigning to `window`, nothing else.
 *
 * `htmx-no-eval.js` stops htmx evaluating attribute strings (MCO-790), so an `hx-on:` or a `js:`
 * value fails on every page rather than only under the CSP.
 *
 * Order is alphabetical and does not matter: nothing here calls into another file at load time.
 * The two SRI-pinned htmx scripts stay separate `<script>` tags in `Layout.kt`; they are not ours.
 */
object ScriptBundle : AssetBundle(dir = "/static/scripts", extension = "js") {

    override val files: List<String> = listOf(
        "alert-container",
        "checklist",
        "confirmation-modal",
        "design-form",
        "design-image-details",
        "design-image-focus",
        "design-source-search",
        "design-ways",
        "dirty-form",
        "dom-actions",
        "farm-modal",
        "farm-suggestions",
        "form-errors",
        "htmx-no-eval",
        "import-review",
        "inline-forms",
        "item-search",
        "nav-drawer",
        "nav-progress",
        "np-menu",
        "project-plan",
        "resource-panel",
        "settings-index",
        "sign-in-forward",
    )

    override fun wrap(content: String): String = "(function () {\n$content\n})();"
}
