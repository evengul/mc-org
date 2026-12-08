---
name: docs-product
description: Design system reference for MC-ORG. Load when reviewing or implementing UI — covers color tokens, typography, spacing, component patterns, motion, and mobile behaviour.
user-invocable: false
---

# Design System Reference

MC-ORG design system. This is the ground truth for all UI implementation and review decisions.

Components are described as built. Where the Webapp coherence pass (Linear project P-MCO-63) has
decided a change that is not built yet, the entry says **Decided, not built** and names the issue
that builds it. Each design round updates this file in the same PR as its implementation.
*(Rewritten to the build on 2026-11-27, MCO-617. Until then it specified a PLAN / EXEC toggle, a
project card and a version-mismatch modal that no longer exist or were never built.)*

## Where the design system lives

Each thing lives in one place:

- **The values** are in `webapp/mc-web/src/main/resources/static/styles/design-tokens.css`, the
  file the app actually renders. Each colour carries its usage note as a comment on its own line.
- **The rules** are here: when to use what, the components and their classes, motion and mobile.
- **The components** are in the code: the DSL under `presentation/templated/dsl/` and the
  stylesheets under `static/styles/` (`docs-frontend` maps them).
- **[SEAM Design System](https://claude.ai/artifact/AYSR427dApGGdLuacvd5r5)** in Claude is
  derived from those and is never edited by hand. It is what design rounds draw with (the
  `claude-design` skill). `python3 webapp/scripts/design-tokens.py` produces its `tokens.json`
  (`css` for `tokens.css`), and this file is published unchanged as its README. When a colour or
  a rule changes, change it here or in `design-tokens.css` in a PR, then republish. The recipe is
  in `claude-design` → "The design system".

---

## Aesthetic Direction

**Tone: Utilitarian-technical with craft DNA.**

The aesthetic should feel like a **technical field notebook** — functional, dense-when-needed, never decorative for its own sake. Think: graph paper, worn UI, high-information density. Not a game UI, not a dashboard SaaS template.

The system must scale between "tap a counter on your phone while mining" and "scan a 200-row resource table on desktop."

---

## Color Tokens

All colors are CSS variables. Never use hardcoded hex values.

The palette is **"Daylight Field Notebook" (Overworld)** — a warm paper + sepia-ink
substrate drawn from the overworld's dirt/sand/wood, with accents borrowed from
overworld materials. It is a **light** theme (there is currently no dark theme).

| Role | Token | Hex |
|------|-------|-----|
| Page edge / app background (sand·dirt) | `--bg-base` | `#EBE1C8` |
| Page surface — cards, panels (paper) | `--bg-surface` | `#F7F0DE` |
| Raised — inputs, row hover, badges | `--bg-raised` | `#FCF7EA` |
| Rule lines, dividers, borders | `--border` | `#D6C6A2` |
| Emphasized rule (hover/focus border) | `--border-strong` | `#C2AE82` |
| Body, headings (sepia ink) | `--text-primary` | `#2A2218` |
| Labels, metadata (faded ink) | `--text-muted` | `#7A6B47` |
| Done items, dimmed content | `--text-disabled` | `#A99B78` |
| **CTA, active toggle, links — "act" (lapis)** | `--accent` | `#24548A` |
| CTA hover | `--accent-hover` | `#1C4470` |
| Accent wash — info callout, badges, focus ring | `--accent-muted` | `#D6E2EC` |
| Text/icon on an accent fill (cream) | `--on-accent` | `#FCF7EA` |
| **Success / status / progress — "done" (grass)** | `--green` | `#4F7A2B` |
| **Warning (wheat-gold)** | `--amber` | `#855A10` |
| **Danger / destructive (redstone)** | `--red` | `#A6321F` |
| Danger hover (darker redstone) | `--red-hover` | `#8B2A1A` |
| Progress bar fill (grass) | `--progress` | `#4F7A2B` |
| Done badge background | `--green-bg` | `#DEE8CB` |
| Blocked badge background | `--red-bg` | `#F0DACF` |

### Role discipline — one hue, one job

Every accent hue maps to **exactly one role**. This is what keeps the UI from
reading as generic SaaS, and it is enforced:

| Overworld material | Token(s) | Job |
|--------------------|----------|-----|
| Sand · dirt · wood | `--bg-*`, `--border*`, `--text-*` | Substrate: surfaces, rules, ink. **Brown is structural, never an accent.** |
| Lapis (sky·water) | `--accent`, `--accent-muted` | **Act**: primary/CTA, links, active states — and **info** (the quiet `--accent-muted` wash) |
| Grass · emerald | `--green`, `--progress` | **Done**: success, status, progress |
| Wheat-gold | `--amber` | Warning |
| Redstone | `--red` | Danger |

Rules that follow from this:

- **Secondary actions are not a second colour** — they're ink-on-paper
  (`.btn--secondary`: raised surface + border + ink). Resist colored secondary buttons.
- **Info is the *quiet* lapis**, not a new hue (we are out of colour-blind-safe hues):
  pale `--accent-muted` wash + ⓘ icon. Solid lapis = act, pale lapis = inform.
- **Primary (lapis) vs success (grass) are separated by hue**, so a CTA never reads
  as "done"; primary vs status badge are further separated by fill-vs-tint.
- **Lapis is ink, not framework blue** (MCO-756). It was #2C6E9E (205° / 56% / 40%), which
  sits among Material's and Bootstrap's blues and read as stock UI on warm paper. Keep it
  deep (≈212°, lightness ≤ 35%): a lighter or more saturated lapis drifts back toward the
  default-blue look, and drops below 4.5:1 on `--bg-base`.

### Colour-blind constraint (load-bearing — the primary user is red-green colour-blind)

- The **only reliably distinguishable axis is blue↔yellow**. The act and status
  anchors (lapis, gold) live on it deliberately. Red/orange/brown/green all collapse
  together — which is why the CTA is **lapis, not copper/green** (copper read as red and
  collided with danger).
- **Never convey state by colour alone.** Success/warning/danger must *also* carry an
  icon or text label. Status badges already do this (they are text-labelled), and notices
  say their state in their first words (`.callout__lead`). Honour this in any new component.

---

## Typography

Two fonts only. Never use other fonts.

- **IBM Plex Mono** (`--font-ui`): UI chrome, headings, badges, labels, nav, toggle states, section headers, button text, counter buttons
- **Inter** (`--font-body`): Body text, table content, prose, anything requiring legibility at small sizes

| Scale | Token | Font | Size | Weight | Usage |
|-------|-------|------|------|--------|-------|
| XS | `--text-xs` | Inter | 11px | 400 | Metadata, timestamps |
| SM | `--text-sm` | Inter | 13px | 400 | Table cells, secondary labels |
| Base | `--text-base` | Inter | 15px | 400 | Body text |
| UI | `--text-ui` | IBM Plex Mono | 13px | 500 | Badges, tags, code-like labels |
| Label | `--text-label` | IBM Plex Mono | 11px | 500 | Section headers (uppercase, tracked) |
| LG | `--text-lg` | IBM Plex Mono | 18px | 600 | Prominent inline figures — "next up" qty/item, hero card names |
| XL | `--text-xl` | IBM Plex Mono | 20px | 600 | In-page view titles — roadmap, import review, idea detail, wizard |

**Page headings (MCO-721).** Every page has one visible `h1`, drawn by `pageHeading()`:
`.page-heading__title`, 24px IBM Plex Mono 600, set on the class, not a token (one step above
`--text-xl`). It names the view or the object (Worlds, Roadmap, World settings, the project's
name, Designs, the design's name, Review import, My drafts, Profile, Admin, the error heading)
and never repeats what the header already says: the world name is not in an h1. Under it, at
most one meta line (`.page-heading__meta`, 13px Inter, muted, values only, at most three, joined
by " · "), never a subtitle that restates the heading. Actions sit to its right. The landing
hero (32px) is not a page heading. Per-page h1 classes do not exist; do not add one.

> There is **no `--text-heading`**. This table used to list one at "18–24px" — a range, not a
> value — and it was never defined in `design-tokens.css`, so the two call sites that trusted
> it rendered at the *inherited* size. MCO-388 folded them into `--text-xl`. Don't reintroduce
> the name; `--text-lg` / `--text-xl` are the two heading steps.

**Section headers** render as: uppercase, letter-spacing 0.08em, muted color, weight 600. Drawn by `sectionHeading(label)` (class `.section-heading`). Example: `NEXT UP`. One per panel, at most three words, nothing after it but a count (AI tells, rule 1).

---

## Spacing

Base unit: 4px. Always use tokens — never raw pixel values.

| Token | Value |
|-------|-------|
| `--space-1` | 4px |
| `--space-2` | 8px |
| `--space-3` | 12px |
| `--space-4` | 16px |
| `--space-5` | 24px |
| `--space-6` | 32px |
| `--space-8` | 48px |

Max content width: `1080px`. Mobile breakpoint: `768px`.

---

## Radius & Elevation

| Token | Value | Use |
|-------|-------|-----|
| `--radius` | 4px | Everything by default — **buttons always**, cards, inputs, panels |
| `--radius-pill` | 999px | The project state badge. **Never buttons**, and no other attribute (AI tells, rule 2). |

4px, from 6px (MCO-756): a squarer corner reads as a placed block rather than a soft app card,
which suits a Minecraft tool, and buttons keep the same corner as the fields beside them. Don't go
to 0: a hard square at 13px type reads as unstyled browser chrome, not as a block.

Shadows are **ink-coloured** — `rgba(42, 34, 24, …)`, i.e. `--text-primary` at low alpha. A
shadow on warm paper is a smudge of the same ink, never a neutral grey halo. Two levels only:

| Token | Value | Use |
|-------|-------|-----|
| `--shadow-card` | `0 1px 2px rgba(42,34,24,0.06)` | A resting card — hero cards on worlds / project list |
| `--shadow-pop` | `0 4px 16px rgba(42,34,24,0.18)` | A layer floating above the page — dropdown, popover |

Do not invent a third level, and do not write a raw `box-shadow` for these two roles. Both
tokens exist because the values had already forked across inline `var(--x, fallback)` call
sites (MCO-388). Two raw `box-shadow`s are sanctioned, neither of them elevation: a
focus/selection ring (`0 0 0 3px var(--accent-muted)`), and the primary button's ink lip
(`inset 0 -2px 0`, see Buttons).

---

## Components

### The list toggle (project page)

The project page opens on its work list. One quiet button under NEXT UP offers whichever view is
not showing: "What I need · edit the list", then "← Back to the work list". It is a ghost button
(`.btn--ghost.btn--sm`), not a pair of tabs: two equal tabs said the two lists were equal, and the
work list is what the page is for (docs-ia, "Project Page"). CSS: `.list-resolution`,
`.list-resolution__option`.

*(This was a two-segment PLAN / EXEC pill, top-right of the project header, until MCO-481, then a
"What I need | How to make it" segmented pill.)*

### Status Badges

Pill badges. IBM Plex Mono. **The meaning is in the text**: a badge always says its state in
words, so it never relies on colour (the colour-blind rule below).

A project's state is `ProjectState`, labelled in `ProjectStateBadge.kt`. As built, its seven
values share four styles:

| State | CSS class | Background | Text |
|-------|-----------|------------|------|
| Pending | `.badge--not-started` | `--bg-raised` | `--text-muted` |
| Active | `.badge--in-progress` | `--accent-muted` | `--accent` |
| Done | `.badge--done` | `--green-bg` | `--green` |
| Paused, Cancelled, Archived, Decommissioned | `.badge--neutral` | — | — |

`.badge--blocked` (`--red-bg` / `--red`) exists for `BadgeStatus.BLOCKED`, which survives at the
roadmap's start card only.

**Decided, not built (Q4, after MCO-609):** Paused, Cancelled, Archived and Decommissioned each get
a visual of their own, and the `ProjectState` labels are used everywhere, the world tally's words
included.

**Glyphs:** a badge may carry a glyph beside its text only where the roadmap needs one in a dense
cell ("◐ building", "‖ paused", "○ planned" on TO BUILD rows). Elsewhere badges are text alone. *(This said "Text-only — no icons in badges"
until 2026-11-27, which the roadmap already broke and which contradicted the glyph-beside-colour
rule. Decision Q4 settled it.)*

### Buttons

IBM Plex Mono, `--text-ui` size, 8px vertical / 16px horizontal padding, `--radius` (**4px**, not pill).

| Variant | CSS class | Use |
|---------|-----------|-----|
| Primary | `.btn--primary` | Main CTA (Generate path, Import, Create) |
| Secondary | `.btn--secondary` | Supporting actions (Add resource, Add task) |
| Ghost | `.btn--ghost` | Tertiary / cancel |
| Danger | `.btn--danger` | Destructive actions |
| Small modifier | `.btn--sm` | Compact contexts |

**Primary is a stamped block of ink, not a flat slab** (MCO-756). A lapis fill with a transparent
border and no edge is Material's contained button one-to-one, and it was the main reason primary
actions read as default Google UI. So `.btn--primary` carries:

- a 1px border in ink at 35% (`rgba(42,34,24,.35)`): darker than the fill, whatever the fill is
- a 2px bottom lip, `inset 0 -2px 0 rgba(42,34,24,.3)`, flipped to the top on `:active`, so a press
  reads as the block going down

Only primary gets this. Secondary and ghost stay ink-on-paper; if every button had a lip, none
would lead.

**An inactive primary is paper, not faded lapis.** `:disabled` draws it as `--bg-raised` with a
dashed `--border-strong` edge and `--text-muted` label. Dashed is the system's "not yet" (as on
`.badge--planned`). Lapis at 40% opacity was the palest, muddiest blue in the app and turned up
exactly where the user waited for something. A control that is inactive by CSS state instead of
by the `disabled` attribute (`.plan-farm-scale__batch-submit`) uses the same look.

### Progress Bar

- Height: 4px by default, 6px on the roadmap's goal panels (`.progress--lg`)
- Fill: `--progress` (accent), full green (`--green`) when complete
- Track: `--bg-raised`
- Border-radius: 2px
- Transition: 200ms ease on width change
- CSS: `.progress`, `.progress__fill`, `.progress__fill--complete`

### Work Row (project page)

One line of the work list (`WorkRow.kt`): item glyph, name and muted kind, the amount still to get,
and a "Log" strip for counting what you gathered. The short tail of the list renders as chips
under "Small jobs". A storage-tracked project shows "from N chests" instead of a typed count.

**Quantities (Q5, MCO-707):** counts are written in the shulker boxes and stacks a player fills.
`Quantity(count, stackSize)` in `ItemQuantity.kt` is the one formatter, and `quantity(parts)` draws
it: each figure, then its unit ("sb", "st") in muted monospace at ¾ of the figure's size.

1. **A list row says how much to fill, rounded up to its largest unit** (`rounded()`). Iron Nugget
   296,800 is "172 sb", Packed Ice 1,281 is "21 st", and below one stack the exact count shows
   ("57"). A count that rounds up to 27 stacks is "1 sb": it is the same box. Next up uses the same
   figure at 18px, and its reason line opens with the exact count ("296,800 items.").
2. **Exact where you log** (`exact()`): the open row ("29 sb 22 st 7 left", "51,527 items · nothing
   gathered yet"), drill nodes, and the resource panel beside its plain "Required" count.
3. **A sum is a plain count** (`formatPlainCount`). Rounded boxes don't add up, so group headers,
   totals and "N% gathered · M to go" stay "127,577".
4. **Stacks follow the item.** A banner's box is 27 × 16; its row says "17 st" with "stacks of 16"
   beside it. An item that doesn't stack is a plain count.
5. **Unknown stack size means a plain count**, never a guess at 64. Stack sizes come from
   `minecraft_items.max_stack_size` (MCO-706) via `StackSizes`, which every surface that writes a
   quantity takes as a required parameter: a default would be a surface that silently shows plain
   counts, and rule 5 makes that look right.
6. **One pair.** Remaining is the figure; the need appears only once something is gathered
   ("left of 2 sb").

The search dropdown shows no quantity. Thresholds and import totals are plain.

**Rates are "N / hour"** (MCO-738, MCO-644): a plain grouped count, a spaced slash and the word,
"82,901 / hour", never "/hr" or "per hour". A rate nobody measured is "rate unknown". A built
farm's MAKES and a design's Makes draw them in the same table: item, then Mode when there is more
than one, then rate. Kotlin writes one through `ratePerHourText`; a rate input has a muted
"/ hour" unit beside it. Several modes on one row are a range with an en dash, "37,600–71,700 /
hour" (the designs page's Makes line, MCO-643).
*(This said `Rates ("1,000/hr") … are plain` until 2026-12-07.)*
An item is drawn everywhere by one component, glyph, name and muted kind (`itemName`, MCO-519); a
quantity that follows the name on its line (the small-job chip) goes in its `trailing` slot.

*(A "Resource Row" with `+1 +64 +1782` counter buttons was specced here until 2026-11-27. 1782
was a typo for 1728, which is 27 × 64. The row it described belonged to the Projects tab, which
MCO-692 removed.)*

### Resource Table ("What I need")

Dense data table: the targets a player defined, behind the list toggle.

- Row height: 40px desktop / 48px mobile (stacked card on mobile)
- Alternating rows: `--bg-surface` / `--bg-raised`
- Sortable columns with sort indicator in muted accent
- Sticky header on overflow
- Table border: 1px `--border` around whole table, no vertical column dividers
- Inline edit: clicking a cell activates inline input — no modal
- Mobile: thead hidden, rows become stacked cards with `data-label` attributes on td
- CSS: `.data-table`, plus `.plan-resource-table` for the project's own (`PlanResourceTable.kt`)

### Notice (callout)

Used for inline warnings, errors, confirmations and notes. **Not a banner. Not full-width.**

- A plain paper box: `--bg-raised`, 1px `--border` all round, `--radius`
- Padding: `--space-3` / `--space-4`; Inter body text
- **The first words say the state** ("Couldn't sign in.", "Blocked:", "Copy this token now.") in
  `.callout__lead`: IBM Plex Mono, weight 600, in the state's colour (`--red` error, `--amber`
  warning, `--green` success; ink for a note). The words carry the state, so colour is never
  alone. A note with no state to report (an explanation) needs no lead.
- No side stripe and no glyph.
- CSS: `.callout`, `.callout__lead`, `.callout__body`; variants `.callout--error`,
  `.callout--success`, `.callout--info`. The default is a warning.

*(Until 2026-11-29 a callout was a 3px coloured left stripe with a glyph (⚠ ✓ ⓘ !). MCO-659 judged
the stripe-and-glyph notice a generated-UI tell: verdict D.)*

### Navigation Header

**Desktop** — 56px tall. Logo left, breadcrumb center-left in IBM Plex Mono `--text-sm`, Designs and Profile links right. No settings gear: settings lives on the thing it configures — a world tab, and a labelled button in the project header (docs-ia, "Navigation Chrome"; MCO-540).

Breadcrumb: Lucide `chevron-right` separators, 16 px, `--text-disabled`, `aria-hidden`. Current page: `--text-primary`, not a link. Prior segments: links.

**Mobile (< 768px)** — 56px tall, three slots: the Seam mark (or ← on a page with a parent) left,
the world name in IBM Plex Mono centred inside a world (a link to the roadmap), ☰ right. Mark, ←
and ☰ are 44px tap targets. ☰ opens a drawer (a modal `dialog`, 320px at most, from the right, with a
scrim): the player's name, the world group inside a world, Worlds / Designs / Profile / Admin, and
Sign out last. The project page has no second bar. The drawer's contents and the role checks are in
docs-ia, "Navigation Chrome".

One breakpoint: every sheet, the header included, treats widths below 768px as the phone
(`max-width: 767px`).

CSS: `.app-header`, `.app-header__desktop`, `.app-header__mobile`, `.app-header__tap`,
`.nav-drawer`, `.nav-drawer__link`, `.breadcrumb`, `.breadcrumb__item`,
`.breadcrumb__item--current`, `.breadcrumb__sep`

### Empty States

**Two-card world home** (the roadmap of a world with no projects):
- Two equal cards, same size, same prominence — never one dominant
- `--bg-surface` with `--border`
- No illustration — copy and structure carry weight
- Mobile: stack vertically, still equal size
- CSS: `.empty-state-cards`, `.empty-card`

**Generic centred empty state (roadmap, etc.):**
- Centred, IBM Plex Mono heading, muted body, single CTA
- CSS: `.empty-state`, `.empty-state__heading`, `.empty-state__body`

**Empty section under a left-aligned header (the empty project):**
- `emptyState(panel = true)`: a bordered `--bg-surface` panel, start-aligned, so it lines up with the
  page's h1. Centred, it floated mid-page away from the header (MCO-611 board E2).
- CSS: `.empty-state--panel`

### Modal

- Backdrop: rgba black 60%, fade-in 150ms
- Modal: `--bg-surface`, `--border`, scale 0.97→1.0 150ms
- Max width: 440px
- CSS: `.modal-backdrop`, `.modal`, `.modal__heading`, `.modal__body`, `.modal__actions`

### Destructive actions

Three tiers (Q6, built in MCO-615). Which action takes which tier is listed in docs-ia; how each
is built is in docs-htmx.

| What | Confirm |
|------|---------|
| A project, world, account or idea | Type its name |
| Anything with children | A modal whose button names the verb |
| A reversible row action | No confirm; an undo toast |

The dialog's copy says what happens, in one or two sentences: the confirm button carries the verb,
the description names what goes with it ("pebblefixture loses access to this world and its
projects"). No "Are you sure", no "cannot be undone": the tier already says that.

Destructive actions live in a danger zone at the foot of the thing's settings page (`dangerZone`),
not in a page header. Project delete has moved there already.

**How the danger zone looks (MCO-659, verdict E; MCO-730 builds it):** the last section, with an
ordinary section rule above it, headed by what it does ("Delete world"), in sentence case, with no
⚠, no red fill and no red border. One sentence says what goes with it, with real numbers. The red
button is its only red. No "there is no going back" and no "this action cannot be undone": the
type-the-name confirm says that by making you do it.

```kotlin
dangerZone(title = "Delete world", sentence = worldDeletionSentence(projects, members)) { dangerButton { … } }
```

`DangerZone.kt` owns the sentences, so the wording is in one tested place: `worldDeletionSentence`
("Its 30 projects and their tasks and resources go with it, for both members."; "for you" with one
member), `projectDeletionSentence` (a zero count is left out; with no resources or tasks, "Its 8
outputs leave the roadmap with it."), `accountDeletionSentence` ("Your designs and comments go with
it. Your 3 worlds stay with their other members."; a world the player is the only member of is named
as going with it). Callers pass counts their route loaded; the template never queries.

### Navigation progress bar

A 3px lapis (`--accent`) line across the top of the viewport, above the sticky header, that says a
clicked link or a submitted form is on its way (MCO-820). Every page change is a full document
load, and the first page after five quiet minutes waits about a second for Neon to wake.

- `pageShell` draws it once (`navProgress()`, `NavProgress.kt`); `nav-progress.js` shows it when a
  same-origin link click or a full-page form submit has taken **200 ms**, and `pageshow` removes it,
  including a back/forward restore from the bfcache. Warm pages arrive first, so it never shows on
  them.
- Not for htmx requests (they are not navigations), new-tab and modifier clicks, `download` links,
  `target` other than `_self`, other origins, or a jump to an anchor on the same page.
- It does not know how far the load has got, so it creeps from 10% to 90% over 8 s and slows as it
  goes; the new page replaces it. Under `prefers-reduced-motion: reduce` it is the same line, full
  width and still.
- `aria-hidden`: the browser already tells a screen reader a page is loading.
- CSS: `.nav-progress`, `.nav-progress.is-active` (`components/nav-progress.css`)

### Task List

- Checkboxes: CSS-styled, 18px, border `--border`, checked: `--green` background
- Done task: `--text-disabled`, strikethrough
- CSS: `.task-list`, `.task-row`, `.task-checkbox`, `.task-row--done`

---

## Iconography

Use **Lucide** icons only. Icons only where they carry meaning not expressed by text.

| Icon | Usage |
|------|-------|
| `←` | Back, only where it stands alone (the phone header); never beside a "Back to …" label |
| `⚙` | Settings, on a button beside its label (`aria-hidden`); never alone, never on a nav tab (MCO-540) |
| `☰` | Hamburger / drawer |
| `+` | Create buttons only (prefer text button over icon-only) |
| `⇄` | A source the player can switch |

*(This table listed `⚠` for the warning callout until 2026-11-29; MCO-659 removed glyphs from
notices.)*

No icon decorations on nav items. No custom icons, apart from the item glyphs, which draw
Minecraft items rather than UI actions (`itemGlyph`).

**Known violations:** the build has one icon system besides the item glyphs and bare Unicode
glyphs (⇄, ⤓, ◐): inline Lucide, now only the breadcrumb's chevron (`lucideSvg`). `lucide()` went
with the Worlds page's icons (MCO-733), which became words: "Pin" / "Pinned", "Open world",
"+ New project", the roster name as the link, the version as muted mono text. (`iconComponent()` was
the other until MCO-606 removed it.) The rule above is the target. Which system survives is an open
decision, not a fix to make in passing.

---

## Motion

Minimal. Functional tool.

| Element | Animation |
|---------|-----------|
| Progress bar fill | 200ms ease on width change |
| Modal | 150ms fade-in + scale 0.97 → 1.0 |
| Between pages | Header held in place, the rest cross-fades, 150ms ease-in-out (MCO-821) |
| Navigation progress bar | After 200 ms, a lapis line creeps 10% → 90% over 8 s; static under reduced motion (MCO-820) |

**Between pages** is the browser's cross-document view transition, opted into in
`components/app-header.css`. Only the header is named (`view-transition-name: app-header` on
`.app-header`). It is sticky, so it is at the same place on every page. Don't name an element that
scrolls with the page, such as the world tabs. A named element animates from its old position to
its new one, so a scrolled page made the tabs slide 600px. A name must appear at most once per
page, or Chromium drops the whole transition. While the phone drawer is open the header is not
named: the drawer is in the top layer, and a named header would be drawn above it. Under
`prefers-reduced-motion: reduce` there is no opt-in and navigation is a plain load. htmx swaps are
same-document and unaffected (htmx's `transitions` config is off). Chromium and Safari 18.2+ draw
it; other browsers load pages as before. *(This row said "Page transitions: None" until
2026-12-08.)*

This table used to carry a fifth row — "Resource counter increment: scale flash 1 → 1.1 → 1,
100ms". The `.counter-flash` class and its `@keyframes` existed in `resource-row.css`, but
**nothing ever applied the class** — no template, no JS — so the flash never shipped. It was
deleted in MCO-394 and the row removed with it. If the counter should flash on increment, that
is a feature to build (the class has to be added by JS on the htmx swap), not a spec to
re-document as though it were live.

---

## Layout Utilities

```css
.container     /* max-width 1080px, centered, horizontal padding */
.surface       /* bg-surface + border + border-radius */
.divider       /* 1px border-top in --border color */
.section-label /* uppercase, tracked, muted label; the shared token. mc-org draws sectionHeading() */
.subtle        /* muted small text */
.is-hidden     /* display: none */
.stack, .stack--xs      /* vertical flex + gap */
.cluster, .cluster--xs  /* horizontal flex + gap */
.mt-4          /* margin-top: var(--space-4) */
```

**There is no Tailwind-style utility layer.** `.flex`, `.flex-col`, `.items-center`,
`.justify-between`, `.gap-1`–`.gap-5`, `.w-full`, `.mt-5`, `.mb-4`, `.mb-5`, `.p-4` and `.p-5`
were listed here for a long time but had **zero users** in the whole codebase, and were deleted
in MCO-394. Layout is done by the component's own class; `.stack` / `.cluster` cover the
genuinely ad-hoc cases. Don't reach for a utility class that isn't in the list above, and don't
re-add the set — write the component's own rule instead.

---

## AI tells

Much of the app's copy and styling was written by agents, and some of it reads as generated
rather than made for this game. MCO-659 (2026-11-29) gave each pattern a verdict. New work follows
these rules, and each design round applies them on its own pages. Where a rule names an issue, the
build still breaks it until that issue lands.

1. **Uppercase letter-spaced labels:** one per panel, naming the panel, at most three words.
   Nothing follows on the line except a count: no em dash, no prose, no "·" chain. Never on table
   column heads, pills, buttons or the footer, and never stacked over a heading that says the same.
2. **Pills:** only the project state badge is a pill. Version, category, difficulty, privacy and
   flags like "slow to gather" are muted monospace text. A control is a button with `--radius`,
   whatever it is, including a source switch.
3. **Glyphs and arrows:** none where the words already say it: no "→ Open world", "See how it
   works →", "← Back to …" or "⚙ Produces". Keep "+" on create buttons and "⇄" on a switchable
   source. No glyphs as list markers; a warning says so in words. The roadmap keeps ◐ ‖ ○ on
   its state labels (Q4); ✓ ⚠ → ↑ ↳ ▸ are gone from it (MCO-726). This rule decides whether a mark appears, not which icon system draws it.
4. **Side stripes:** a coloured left edge marks a selection (the current drill node, the open
   row), never a notice or a card. Notices follow "Notice (callout)" above.
5. **Danger zone:** see "Destructive actions".
6. **Avatars:** no letter-in-a-circle avatars. The player's head is built (MCO-722): the face and hat
   layer of their Minecraft skin, drawn server-side from Mojang's skin data, square with no radius,
   24 px in the header and 32 px in the drawer, served from our own origin and never from a
   third-party head service (privacy). Where there is no skin the name stands alone: no image, no
   placeholder letter.
7. **Copy, sentence by sentence:** no em dash as the joint of a sentence; use a period or a colon,
   and don't swap it for a comma. "·" only between short values ("0% gathered · 813,669 to go"),
   at most three. No *rather than* or *X, not Y* correctives: say the positive. Don't pad lists to
   three. Sentence case in headings. Straight quotes.
8. **Copy, page by page:** no subtitle that restates its heading ("Configure basic settings for your
   world"), no stock phrases ("without leaving the field", "At a glance", "get started quickly"),
   and no boilerplate from other products ("there is no going back"). Empty states name the
   situation ("Nobody has been invited yet."), not the filter.
9. **The catalogue:** the vocabulary and habits on [Wikipedia: Signs of AI
   writing](https://en.wikipedia.org/wiki/Wikipedia:Signs_of_AI_writing) (*crucial, seamless,
   leverage, serves as, in summary, it's important to note…*) have zero hits in the app. Keep it
   that way.
10. **Bold lead-ins** only when the lead is a state ("Typed by hand.").

What reads as Seam's own, and stays: the paper and lapis palette, monospace numerals, the
graph-paper supply graph, the green farm cards, the dense item tables with Log buttons, and dashed
lines for supply from upcoming farms.

Rewording existing copy to rules 7–8 is MCO-616's job, so each string is rewritten once.

## What Never Changes

These rules apply to every UI implementation without exception:

- No hardcoded colors — always CSS variables
- No inline `style =` — always CSS classes
- No fonts other than IBM Plex Mono and Inter
- No icons other than Lucide
- No pill border-radius on buttons — always `--radius` (4px)
- Status badges say their state in words; a glyph beside the words only in the roadmap's dense cells
- Notices are boxes that say their state in words — never a side stripe, never a full-width banner
- Mobile minimum tap target: 36px for counter buttons, 44px for primary actions
- Each accent hue keeps one role: lapis = act/info, grass = done, gold = warn, redstone = danger, brown = structure
- Never convey state by colour alone — success/warning/danger also carry an icon or text label (the primary user is red-green colour-blind)

---

## Living Reference

A static gallery of every component on the live tokens lives at
**`/static/styleguide.html`** (no auth). Use it to eyeball palette/token changes
in one place before rolling them across real pages. Source:
`static/styleguide.html` + `static/styles/pages/styleguide.css`.

It is stale: it predates the roadmap's `rmg-*` vocabulary and the work row. Regenerate it after the
design rounds rather than patching it now.