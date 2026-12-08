---
name: docs-frontend
description: Frontend implementation reference for MC-ORG's design system — Kotlin HTML DSL component functions, CSS component classes, design tokens, layout utilities, the page shell, and type-safe links. Use when writing or editing templates, picking a button/badge/modal/card/section component, applying a CSS class or token, or building a new page.
user-invocable: false
---

# Frontend Implementation Reference

How to build UI in MC-ORG's "technical field notebook" design system. Server-side rendered Kotlin HTML
DSL + HTMX. Light "paper" theme — the "Daylight Field Notebook" Overworld palette (warm paper + sepia ink).

**This skill = how to write it** (DSL function names, CSS class names, tokens that actually exist in code).
For the *why* — visual spec, motion, mobile rules, design rationale — load `docs-product`.
For the full `hx*` helper catalogue and swap mechanics, load `docs-htmx`.

Everything named here exists in the code. *(Until 2026-11-27, MCO-617, this file also documented
`planExecuteToggle`, `worldCard`, `planProjectCard`, `projectCard` and settings tabs, none of which
existed any more.)*

DSL lives in `webapp/mc-web/src/main/kotlin/app/mcorg/presentation/templated/dsl/`.
CSS lives in `webapp/mc-web/src/main/resources/static/styles/`.

---

## Page shell

`pageShell()` replaces the old `createPage()`. It emits the full HTML document, links the one
stylesheet bundle, loads HTMX from CDN, and auto-injects the shared confirm-delete modal and the
toast/alert container.

```kotlin
pageShell(
    pageTitle = "Seam — Survival",
    user = user,                                   // TokenProfile? — gates Profile link in header
) {
    appHeader(worldName = "Survival", worldId = 1, user = user) {
        link("Worlds", "/worlds").current("Survival")
    }
    main {
        container {
            worldBar(worldId = 1, active = WorldTab.ROADMAP, isWorldAdmin = true) {
                newProjectAffordance(worldId = 1)          // "+ New project", the bar's one action
            }
            // page body
        }
    }
}
```

`worldBar` (`Navigation.kt`) draws the world tabs, Roadmap and Settings (admins only), with an
optional action slot on the right. The phone header and its drawer are part of `appHeader`
(MCO-718): pass `isWorldAdmin`, `back = HeaderBack(href, label)` on a page with a parent, and
`projectSettingsHref` on a project page.

**There is no per-page stylesheet or script list** (MCO-514, MCO-547). Every sheet under
`static/styles/` is in one bundle, `StylesheetBundle.kt`, served at `/static/seam.<hash>.css`,
and every script under `static/scripts/` is in `ScriptBundle.kt` at `/static/seam.<hash>.js`,
deferred — so a component's CSS and JS travel with its markup to every page, including htmx
fragments from shared endpoints. Adding a file means adding it *and* its name to the bundle
object; `StylesheetBundleTest` / `ScriptBundleTest` fail until the two agree. Rules, all
test-enforced:

- **Never link a stylesheet or script by hand** — no `"/static/styles/..."` or
  `"/static/scripts/..."` in a template.
- **A page sheet must not re-declare a component's bare class** (`.badge { }` in `idea-hub.css`).
  It used to override only on that page; in one bundle it overrides everywhere. Scope it to the
  page's own markup (`.idea-detail__badges .badge { }`) or change the component.
- **A script runs on every page**, so it delegates from the document or looks its element up and
  returns when it is missing. It exposes behaviour only by assigning to `window.<name>`, and each
  such name is defined in exactly one file. Item-search results are picked by `item-search.js`'s
  click listener; a new combo renders the `.item-search-combo` class hooks, not a handler.
- **No inline JavaScript in a template** (MCO-789, for MCO-415's CSP): no `attributes["on…"]`, no
  kotlinx `onClick =`, no `script { unsafe { } }`. Put a `data-` attribute on the element and one
  delegated listener per behaviour in the bundle. Reuse the shared verbs in `dom-actions.js` before
  inventing one: `data-open-dialog="<id>"`, `data-close-dialog`, `data-close-on-backdrop` (on the
  dialog), `data-remove-closest="<selector>"`, `data-submit-progress="<id>"` (on a form). A
  behaviour of one feature gets a namespaced hook in its own file (`data-task-add-toggle`,
  `data-project-edit`). Every `data-` name a template emits must be read by some bundle script or
  stylesheet. No `hx-on` and no `js:` value either (MCO-790): after a request, use
  `hxOnSuccess(OnSuccess…)`; for a search, `name="q"` on the input and plain JSON `hx-vals`. The
  CSP has no `'unsafe-eval'`. *(Nothing is exempt since MCO-549, the design form included.)*
- **Markup a script copies is rendered by Kotlin**, in a `<template>` that names its placeholders
  (`data-mode-index-token`, `data-item-token`; `formTemplate` in `createwizard/`), so no script
  rebuilds markup or has server values written into it.

`pageShell` also draws the navigation progress bar (`navProgress()`, MCO-820) first in `body`.
Nothing calls it; a full-page navigation that takes 200 ms shows it (docs-product, "Navigation
progress bar"). A plain `<a href>` or non-htmx `form` gets it for free.

GET handlers return a full `pageShell { }`. Mutating handlers (POST/PUT/PATCH/DELETE) return HTML
**fragments**, never a full page.

---

## Design tokens

Defined in `design-tokens.css`. Never hardcode hex, px, or font names — always `var(--token)`.

**Color:** `--bg-base` `--bg-surface` `--bg-raised` `--border` `--border-strong` · `--text-primary`
`--text-muted` `--text-disabled` · `--accent` (lapis — act/links) `--accent-hover` `--accent-muted` (info
wash + badges + focus ring) `--on-accent` (cream text on an accent fill) · `--green` (done) `--amber` (warn)
`--red` (danger) `--red-hover` · `--progress` `--green-bg` `--red-bg`. **One hue, one role** — see
`docs-product` for the full palette map and the load-bearing colour-blind constraint (never signal state by
colour alone).

**Fonts:** `--font-ui` (IBM Plex Mono — chrome, headings, badges, labels, buttons) ·
`--font-body` (Inter — body text, table cells, prose)

**Type scale:** `--text-xs` 11px · `--text-sm` 13px · `--text-base` 15px · `--text-ui` 13px ·
`--text-label` 11px · `--text-lg` 18px · `--text-xl` 20px (in-page view titles). There is **no**
`--text-heading` — it was a documented-but-undefined phantom, folded into `--text-xl` by MCO-388.

**Spacing (4px grid):** `--space-1` 4 · `--space-2` 8 · `--space-3` 12 · `--space-4` 16 · `--space-5` 24 ·
`--space-6` 32 · `--space-8` 48 · `--space-10` 80

**Layout:** `--max-width` 1080px · `--breakpoint-mobile` 768px · `--radius` 4px · `--radius-pill` 999px
(badges/chips only, never buttons) · `--transition-base` 150ms ease-in-out

**Elevation:** `--shadow-card` (resting card) · `--shadow-pop` (dropdown/popover). Ink-coloured, two
levels only — don't write a raw `box-shadow` for either role.

---

## Layout & utility classes

From `design-tokens.css`. Prefer the DSL wrappers; drop to raw classes for ad-hoc layout.

| DSL | HTML | Notes |
|-----|------|-------|
| `container { }` | `.container` | max-width 1080px, centered, horizontal padding |
| `surface { }` | `.surface` | bg-surface + border + radius (card panel) |
| `divider()` | `.divider` | 1px top border in `--border` |
| `pageHeading(title, meta?, actions?)` | `.page-heading` | The page's one `h1` (24px), an optional meta line of values under it, and an optional action slot to its right. Every page heads itself with this (MCO-721); no per-page h1 classes. Typography rule: docs-product. |

Utility classes (use directly): `.subtle` (muted
small text) · `.is-hidden` (display:none) · `.stack` / `.stack--xs` (vertical flex gap) · `.cluster` /
`.cluster--xs` (horizontal flex gap) · `.mt-4`.

That is the whole list. The Tailwind-style set (`.flex`, `.gap-*`, `.w-full`, `.p-4`, …) was documented
here but had zero users anywhere in the codebase and was deleted in MCO-394 — layout goes in the
component's own class. Don't re-add it.

---

## Buttons (`Buttons.kt`)

Every `.btn` in the app is drawn through these helpers; no Kotlin file outside `Buttons.kt` writes
a `btn--` class (MCO-606). The block is the element's own (`BUTTON.()` / `A.()`), so `type`, `id`,
`disabled`, `name`, `value` and the `hx*` helpers go inside it as on a raw element.

```kotlin
primaryButton { +"Create" }                         // .btn--primary  — main CTA (accent)
secondaryButton { +"Add task" }                     // .btn--secondary — supporting (raised bg)
ghostButton { +"Cancel" }                           // .btn--ghost     — tertiary
dangerButton { +"Delete" }                          // .btn--danger    — destructive
ghostButton(small = true, classes = "work-row__source") { … }   // .btn--sm + the caller's hook
styledButton(if (primary) ButtonVariant.PRIMARY else ButtonVariant.SECONDARY) { … }  // chosen at runtime
linkButton(ButtonVariant.SECONDARY, href = "/auth/sign-out") { +"Sign out" }       // navigation
span(buttonClasses(ButtonVariant.GHOST, small = true)) { +"Show all" }   // a summary's label, a script string
```

- **No `type` is set for you.** Inside a form a bare `button` submits, so a button that must not
  says `type = ButtonType.button`, as it would on a raw element.
- `buttonClasses(...)` is for what cannot be a `button` or an `a`: the `span` that labels a
  `summary` toggle, a `createHTML()` fragment, and markup written into a script string.
- An icon-only button is a ghost button with a text label ("Remove") and an `aria-label`.
  `iconButton`, `GenericButton` and the 48px SVG icon set behind them were removed in MCO-606.

**Button-like controls that are components of their own**, not button variants: each has its own
class and look, and stays that way until a design round says otherwise. `np-menu__door` (the
"+ New project" doors), `pin-btn` (the Worlds pin), `chip`
(capsule filter), `work-row__tick` (work-list checkbox), `resource-panel__close-btn` and
`modal__close-btn` (× close).

---

## Badges (`Badge.kt`)

```kotlin
projectStateBadge(project.state)              // ProjectStateBadge.kt — a project's state, everywhere
badge("v1.21", BadgeVariant.NEUTRAL)          // NEUTRAL | ACCENT | DANGER
statusBadge(BadgeStatus.IN_PROGRESS)          // NOT_STARTED | IN_PROGRESS | DONE | BLOCKED
```

`projectStateBadge` is the one to use for a project: it labels the seven `ProjectState` values and
maps them onto four badge styles (docs-product, "Status Badges"). `statusBadge` survives at the
roadmap's start card only. A badge says its state in words; a glyph beside the words only in the
roadmap's dense cells.

## Progress bar (`ProgressBar.kt`)

```kotlin
progressBar(current = 32, total = 64)              // 4px, .progress
progressBar(current, total, large = true)          // 6px, .progress--lg (project cards)
```

Fill turns green (`.progress__fill--complete`) at 100%. Width is a computed inline `style` — this is the one
sanctioned inline-style exception (a dynamic percentage can't be a class).

## Section heading (`Section.kt`)

One way to name a block of a page: the roadmap's uppercase label with an optional muted note beside
it (MCO-606 made it the shared one; it replaced seven heading patterns).

```kotlin
sectionHeading("Worth a farm")                                 // <span class="section-heading" role="heading" aria-level="2">
sectionHeading("Settled loops · 2", note = "farms that supply each other, in the order you chose")
sectionHeading("Choose source", classes = "picker__label")   // with the caller's hook
sectionHeading("Send invitation", level = 3)                   // a part of a section
sectionHeading(classes = "…") { +"Prerequisites"; span { +"3" } }      // when the label has markup
```

- It is a `span` drawn as a block, so it is valid inside a `summary` and starts its own line.
  The note follows the label; the element holding both lays them out (the roadmap's `rmg-*__head`
  rows are flex).
- `role="heading"` with `aria-level` makes the page an outline for a screen reader. 2 is a block of
  the page or of a panel. 3 is a part of a section (a form inside a settings section) and is drawn
  in sentence case at `--text-sm`, so it reads as part of the label above it, not as a sibling.
- `.section-label` still exists in `design-tokens.css` because the token file is the shared
  contract the other Seam surfaces vendor. mc-org itself draws no `.section-label` any more.

`section(...)` is a stacked block with its heading drawn through `sectionHeading`:

```kotlin
section(title = "Members", subtitle = "Who can see and edit this world.", tight = false, card = false) {
    // DIV body
}
```

`card = true` wraps the body in `.section__card`, and `tight = true` reduces vertical rhythm.
Settings, profile, admin and the device-link page are built from it.

## Empty states (`EmptyState.kt`)

Two forms. A page or section with nothing in it yet is `emptyState`. A list with no rows, inside a
page that has other content, is `emptyNote`.

```kotlin
emptyState("No gathering plan yet", body = "Add what the build needs, and the plan is worked out from it.",
           id = "plan-empty-state") {
    secondaryButton(small = true) { +"Add resources" }       // the way out, optional
}
emptyState("No gathering plan yet", glyph = { … }, richBody = { … }) { … }          // glyph and richBody are optional
emptyState("Nothing planned yet.", body = …, panel = true) { … }  // .empty-state--panel: boxed, start-aligned
emptyNote("No source selected")                                  // p.empty-note
emptyStateCards(id = "world-empty") { … }                        // the world's two door cards
```

- `emptyState` takes its look from the Worlds page's first-run state (2026-07), the newest of the
  ones it replaced: a heading in the page's own ink, a muted line, then the actions stacked. The
  heading is `--text-lg`, under the page title; `pageHeading = true` makes it the page's `h1`, at
  the Worlds page's 22px.
- `panel = true` is for an empty section under a header that starts on the left (the empty
  project, MCO-813): a bordered `--bg-surface` box, start-aligned, heading at `--text-base` as
  MCO-611 board E2 drew it. Centred, the block floated mid-page away from the h1.
- `emptyNote` is the roadmap's ordering line: muted body text, `--text-sm`, no box.
- A list whose rows are a component keeps its own empty row: `personRow(empty = true)`,
  `data-table__empty`, `task-list__empty` (whose `li` holds an `emptyNote`). `worldTally` and the
  Worlds hero's "No projects yet" line are states of those components, not empty states.

## Modals (`Modal.kt`)

Every dialog is a `modal()` (owner's decision, MCO-606). `modalForm` was removed: a dialog that
submits writes its own `form` inside the body.

```kotlin
modal(id = "create-project-modal", title = "Create Project") {
    form {
        hxPost("/worlds/$worldId/projects"); hxTarget("this"); hxSwap("afterbegin")
        hxOnSuccess("this.reset(); this.closest('dialog')?.close()")
        input(classes = "form-control") { name = "name" }
        fieldError("name")
        modalActions { primaryButton { type = ButtonType.submit; +"Create" } }
    }
}
```

- Close an htmx form's dialog in `hxOnSuccess`, as above. Closing only on success is what keeps a
  validation message visible (MCO-591).
- A plain or multipart POST (the schematic uploads) is a `form` with `method`/`encType` like any other.
- `modalActions { }` belongs inside the body: `.modal__actions` has no padding of its own.
- `title = null` leaves the heading empty for a script to fill, `headingId` names it, `closeButton`
  draws a × button, and `dialog = { … }` sets attributes on the `dialog` element. The shared
  `confirmModal()` uses all four; it is what `hxConfirm(...)` (docs-htmx) opens, and its buttons
  are empty until the trigger names them.
- `dialog#resource-panel` on the project page does not go through `modal()`. It is the slide-over
  panel (bottom sheet on a phone), styled by `resource-panel.css`, opened with `showModal()`, so the
  rest of the page is inert while it is open.

Open one with a button carrying `data-open-dialog="<id>"`; a button inside closes it with
`data-close-dialog` (both `dom-actions.js`). A script calls `showModal()` / `close()` itself.

## Task list (`TaskList.kt`)

```kotlin
taskList(worldId, projectId, tasks) { }     // <ul id="task-list"> of taskRowItem
addTaskInline(worldId, projectId)           // inline "+ Add task" reveal-form
```

`taskRowFragment(worldId, projectId, task)` returns a single `<li>` string for HTMX afterbegin swaps.
Checkboxes `hx-patch` the complete endpoint; a done row's name gets `.task-row__name--done`.

## Chest counts (`pages/ChestCounts.kt`)

```kotlin
driftChip(worldId, projectId, rowId, resourceId, itemName, current, measured)  // chests ≠ typed count
followedLabel(measured, followed)    // "from 4 chests · 2m ago" on a storage-tracked project
```

`driftChip` renders only on disagreement and offers "Set to N", which posts `/adopt` and replaces
`#rowId`. Styles are `.resource-row__drift*`, `.resource-row__adopt` and `.followed-count` in
`components/resource-row.css`.

## Page components

- **Work row** (`pages/WorkRow.kt`): `workRowCollapsed` / `workRowStrip` draw one line of the
  project's work list and its "Log" strip; `smallJobChip` the short tail. Each has an `…Html`
  twin that returns the fragment string for an htmx swap.
- **Items:** `itemName(itemId, name, size)` (`ItemName.kt`) is how an item is drawn: glyph, name,
  and the catalog's " (Block)" / " (Item)" suffix as a muted lowercase kind. Pass the stored name;
  never strip the suffix by hand. `ItemSize.CHIP` (14px, no kind), `ROW` (16px, the default),
  `FEATURE` (20px, beside a large figure). `nameClasses` keeps a surface's own type class on the
  name; `flags` are muted attributes ("· farm-scale"), never pills; `trailing` is the slot after
  the item (a rate, or a quantity on the name's line, as the small-job chip). A parent's
  `text-decoration` does not reach inside it (inline-flex), so strike `.item-name__name`.
  `itemGlyph(itemId, size)` (`ItemGlyphIcon.kt`) is the bare glyph, for where no name is written.
- **Quantities** (`ItemQuantity.kt`, `components/quantity.css`): `Quantity(count, stackSize)` with
  `.rounded()` for a list row ("172 sb") and `.exact()` where you log ("29 sb 22 st 7");
  `quantity(parts, classes, suffix)` draws them, the figure in the surface's type and the unit
  muted. Get the stack size from `StackSizes` (`stackSizesForWorld(worldId)`) — a required
  parameter on every surface, never defaulted. `formatPlainCount(n)` writes "101,121" for sums.
  The rules are docs-product's Work Row section.
- **World empty state** (`pages/NewProjectDoors.kt`): `worldEmptyState(worldId)`, the two equal
  cards; `newProjectMenu(worldId)` (`NewProjectMenu.kt`) is the "+ New project" menu whose three
  doors the first card repeats.
- **World tally** (`WorldTally.kt`): `worldTally(tally, compact)`, the Worlds page's
  "N in flight · N done" line.
- **Danger zone** (`DangerZone.kt`): `dangerZone(title, description) { }`, last on a settings page.
- **Person row** (`PersonRow.kt`): `personRow(...)` for members and invitations.

The draft list (`idea/DraftListPage.kt`) draws its own `.draft-card` (`pages/draft-list.css`).

## Toasts / alerts (`Alert.kt`)

`pageShell` injects `alertContainer()` (`<ul id="alert-container">`). To push a toast from a fragment
response, render an `<li>` via `createAlert`:

```kotlin
createAlert(id = "toast-1", type = AlertType.SUCCESS, title = "Saved", message = null)
// types: SUCCESS | ERROR | WARNING | INFO. SUCCESS/INFO auto-close after 3s.
```

An undo toast (tier 3 of the destructive-action rule) is `undoToast(...)`, also in `Alert.kt`; see
docs-htmx → "Destructive actions: three tiers".

## Icons (`Lucide.kt`)

```kotlin
lucideSvg("chevron-right", 16)                       // inline Lucide <svg class="icon"> as a string
```

The one icon helper, and it draws one icon: the breadcrumb's chevron. `lucide()`, which emitted an
icon as a child of any element, had no caller once the Worlds page went to words (MCO-733) and was
removed. A new icon is a new path in `lucidePath`, and a reason first. The app's own 48px SVG set (`Icons.kt`, `iconComponent`) went with
`iconButton` in MCO-606. `/static/icons/` now holds only the item glyphs and the Microsoft logo on
the sign-in page.

---

## Forms (`form.css`)

`.form-control` is the base class for `input` / `select` / `textarea`:

```kotlin
input(classes = "form-control") { name = "name"; placeholder = "Project name" }
textarea(classes = "form-control") { name = "description" }
select(classes = "form-control") { ... }
```

Supporting classes: `.is-invalid` (error border) · `.form-error` / `.validation-error-message` (red message,
default HTMX error target is `.form-error`) · `.form-help-text` · `.required-indicator` · `.form-suffix`
(unit label) · `.filter-radio-label` / `.filter-checkbox-label` (styled radio/checkbox option rows).

---

## Data table & callout — CSS classes, no DSL helper

`.data-table` (`data-table.css`) and `.callout` (`callout.css`) are styled CSS classes with no DSL wrapper —
render the markup directly. Build a data table on a raw `table`:

```kotlin
table(classes = "data-table") {
    thead { tr { th { +"Item" }; th { +"Qty" }; th { +"Source" } } }
    tbody { /* rows; on mobile use data-label attrs per docs-product */ }
}
```

For a notice, emit the `.callout` structure directly: a bordered paper box whose first words say the
state. No glyph and no side stripe (MCO-659).

```kotlin
div("callout callout--error") {                        // default = warning; --error | --success | --info
    div("callout__body") {
        span("callout__lead") { +"Couldn't load this world's server connection." }  // the state, in words
        +" Reload the page, or try again in a minute."
    }
}
```

The lead takes the variant's colour; an `--info` note that only explains something needs none. If a
reusable DSL helper is worth adding, build it against these classes.

---

## Type-safe links (`Link.kt`)

Build URLs through the `Link` sealed interface, not string literals. `.to` yields the path.

```kotlin
Link.Worlds.to                                   // /worlds
Link.Worlds.world(worldId).to                    // /worlds/{id} (redirects to the roadmap)
Link.Worlds.world(worldId).roadmap().to          // /worlds/{id}/roadmap — where a world opens
Link.Worlds.world(worldId).project(pid).to       // /worlds/{id}/projects/{pid}
Link.Worlds.world(worldId).project(pid).settings().to       // .../projects/{pid}/settings
Link.Worlds.world(worldId).project(pid).tasks().task(tid)   // .../tasks/{tid}
Link.Worlds.world(worldId).settings().to         // /worlds/{id}/settings
Link.Ideas.to / Link.Ideas.single(id)
Link.Profile.to · Link.AdminDashboard.to · Link.Home.to
```

URLs follow the IA scheme (`/worlds/:worldId/...`) — there is no `/app/` prefix anymore.

---

## HTMX in new pages

Helpers (`hxGet/hxPost/hxPut/hxPatch/hxDelete`, `hxTarget`, `hxSwap`, `hxTrigger`, `hxPushUrl`, `hxInclude`,
`hxOutOfBands`, `hxDeleteWithConfirm`) and swap mechanics, including what htmx 4 changed, are catalogued
in **docs-htmx** — load it for fragment/OOB/inline-edit patterns. Two new-system specifics:

- Use `Link.*.to` for HTMX URLs (`/worlds/...` routes — no `/app/` prefix), and the button classes
  shown above. docs-htmx examples use the current system.
- Response element `id` must match the `hxTarget` selector; mutating handlers return fragments only.

---

## Hard rules

- Follow docs-product's **AI tells** list: uppercase labels, pills, glyphs, side stripes, the danger
  zone, avatars and copy each have a rule there (MCO-659).

- No inline `style =` — use CSS classes. (Sole exception: a computed dimension like progress-bar width.)
- No hardcoded colors / px / font names — always `var(--token)`.
- Only IBM Plex Mono (`--font-ui`) and Inter (`--font-body`).
- Buttons use `--radius` (4px), never pill.
- Status badges say their state in words; warning callouts are left-border, never full-width banners.
- Import `kotlinx.html.stream.createHTML` — never `kotlinx.html.createHTML`.
- All responses are HTML fragments — never JSON.
