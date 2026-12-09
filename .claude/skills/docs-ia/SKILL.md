---
name: docs-ia
description: Information architecture reference for Seam (MC-ORG). Load when evaluating feature scope, URL structure, navigation and header behaviour, what each page is for and what it contains, where a feature belongs, the project page's work list vs "What I need", the world's roadmap, settings pages, or the coherence-pass decisions (state vocabulary, quantities, destructive-action tiers).
user-invocable: false
---

# Information Architecture Reference

How Seam's pages fit together, and why. This file describes the app as it is built. Where a
decision has been made and not yet built, it is marked **Decided, not built** and names the issue
that builds it. Read those as the target, not as a description of the code.

*(This file was rewritten on 2026-11-27 (MCO-617) to match the build and the decisions of the
Webapp coherence pass (Linear project P-MCO-63). Until then its spine was a per-project,
server-persisted Plan/Execute toggle that MCO-481 had removed, and it described a mobile drawer
that was never built. Each design round updates this file in the same PR as its implementation.)*

---

## Core Principles

1. **Start flat, grow deep.** Every user lands on the same page structure. Complexity is reachable through contextual links. No persona gates, no mandatory setup flows.

2. **Resume the world, not the project.** The app knows which world you were in and opens it on its **roadmap**. Projects are not pinned in session. *(This said "lands you on the project list" until 2026-10-07. MCO-474 moved the world's home to the roadmap; MCO-586 moved the last links that still treated the list as home.)*

3. **The project page is the plan.** A project page opens on how to make it: the work list, ordered and grouped, with one next move. "What I need", the list of targets the player defined, is where that list is changed and the checklist read at the end. It is not a second equal view. *(This said "Plan and execute are views, not modes", with a per-project toggle stored server-side, until 2026-11-27. MCO-481 removed the toggle; decision Q2 of the coherence pass made the plan the page.)*

4. **One derivation, many surfaces.** A number shown in two places is computed once. Gathered / required is one definition everywhere (`GetGatherProgressStep`), and the roadmap's sections and the project page agree on it. Every extra view of the same data is another place a fix has to land: MCO-318 and MCO-505 were drift between two such views.

5. **Mobile is a first-class surface.** Every page must function well at narrow width with large tap targets. The roadmap's graph exists on mobile but is not optimised for it.

6. **No entry point bias.** When a world has no projects, both creation paths are presented as equals. Neither is the default.

---

## URL Structure

```
/                                                        → redirect (JWT logic)
/auth/sign-in                                            → landing + sign-in
/auth/sign-out?error=                                    → signed out, with the reason
/privacy                                                 → privacy page (public)
/worlds                                                  → world list
/worlds/:worldId                                         → redirect to the roadmap (non-permanent)
/worlds/:worldId/roadmap                                 → Roadmap tab (world home)
/worlds/:worldId/settings                                → Settings tab (world settings, admins)
/worlds/:worldId/projects/:projectId                     → project page
/worlds/:worldId/projects/:projectId?drill=:itemId       → the project page with one target's source chain open
/worlds/:worldId/projects/:projectId/settings            → project settings
/designs                                                 → design library
/designs/:ideaId                                         → one design
/designs/create, /designs/drafts/:draftId/edit           → draft list, draft form
/profile                                                 → profile (your worlds, admin, sign out, delete account)
/admin                                                   → superadmin only; 404 for everyone else
/link                                                    → device-code approval for the Seam Notebook mod
/api/v1/...                                              → the mod's JSON API (the one JSON carve-out)
```

No mode in the URL. Every URL is real, shareable, and bookmarkable. `?drill=` is one: a reload or a shared link opens the same chain.

Creating a project has no URL of its own (a `POST` to `/worlds/:worldId/projects`, which has no `GET` since MCO-692). "+ New project" opens a dialog on the roadmap, and every way of creating one project (blank, from a schematic, recording an existing farm, importing a single idea) lands on the new project's page. A batch import is the exception: it moves to the next design in the batch, and at the end back to where the batch started (MCO-459, `ImportQueue`). `/worlds/:worldId/roadmap#new` opens that menu on arrival, for links from outside the world such as the Worlds page.

Links that leave a project or a world-level flow without a destination of their own (deleting a project, the project page's mobile back button, cancelling an import review) go to the roadmap, because that is where the world opens. Links that name a tab on purpose (the tabs themselves) keep it.

The redirect on `/worlds/:worldId` is deliberately not permanent: a 301 is cached indefinitely by every browser that followed it, which is how the old one to `/projects` outlived the change.

---

## JWT Context Logic

- `activeWorldId` stored in JWT — set when entering a world, cleared on explicit world switch
- `activeProjectId` — **not stored**. Users switch projects freely; pinning creates friction.

### Redirect on `/`

```
if no activeWorldId → /worlds
if activeWorldId    → /worlds/:activeWorldId/roadmap
```

---

## Navigation Chrome

### As built

**Desktop (≥ 768px)** — one header (`appHeader` in `Navigation.kt`):

```
[Logo]   Worlds › [World Name] › [Project]             Designs   Profile
```

**Mobile (< 768px)** — one A-row header, 56px, three slots:

```
[Seam mark]            [World Name]                          ☰
[←]                    [World Name]                          ☰      (a page with a parent)
```

- **Left:** the Seam mark, linking to `/`. On a page with a parent it is **←** instead: the project
  page goes to the roadmap, project settings to the project, a design to Designs, a draft to My
  drafts, Admin to Profile (also the drafts list to Designs and import review to the roadmap).
  Pages pass it as `appHeader(back = HeaderBack(href, label))`.
- **Centre:** inside a world, the world name, linking to the roadmap. Outside a world, empty.
- **Right:** ☰, which opens the drawer.

The **drawer** (`dialog.nav-drawer`, opened by `nav-drawer.js`; Escape and a tap on the scrim close
it, the browser handles focus) holds, top to bottom: the player's name; inside a world, the world's
name and Roadmap, World settings (world admins) and Project settings (on a project page); Worlds
(with its count where the page already knows it, which is the Worlds page), Designs, Profile and
Admin (superadmins); Sign out last. The worlds themselves are not listed — the list does not fit once
a player has many. Role checks are the routes' own: `appHeader` takes `isWorldAdmin` and
`projectSettingsHref` from what the page's route already resolved, and the superadmin check from the
token; the template never queries. A page that does not know the player's world role (import review)
shows no World settings.

The project page has **no second bar** at any width; its desktop `Settings` button stays.

The phone/desktop line is one value everywhere: below 768px is the phone (`max-width: 767px`), at
768px and above is desktop. Every sheet uses it, the header included.

The app header carries no settings link outside the drawer. Settings belongs to the thing it configures: world settings is a world tab, and project settings is a labelled `⚙ Settings` button in the project's own header. *(Until 2026-10-09 a bare ⚙ at the far end of the app header led to world settings, for admins, on the roadmap and project list only. MCO-540 moved it: the gear was too small and too far from the page it configured.)*

No persistent bottom nav.

### World bar

Every world tab carries the same bar under the header (`worldBar` in `Navigation.kt`):

```
Roadmap · Settings                               [+ New project]
```

Roadmap is first and is where the world opens. "+ New project" sits in the bar rather than in a page's own toolbar. The Settings tab has no action, since creating a project is not a setting. **Settings is drawn for admins only**: its route is admin-gated, and a tab that answers 403 is worse than no tab.

### Breadcrumb by page

The breadcrumb locates the *world*; which section of it you are in is the tab. So every tab shares one breadcrumb, and a world name in a breadcrumb links to the roadmap.

| Page | Breadcrumb |
|------|-----------|
| World list | *(none)* |
| Roadmap tab | Worlds › [World Name] |
| Settings tab | Worlds › [World Name] |
| Project page | Worlds › [World Name] › [Project Name] |
| Project settings | Worlds › [World Name] › [Project Name] › Settings |
| Design library | Designs |
| One design | Designs › [Design Name] |
| My drafts | Designs › My drafts |
| A draft | Designs › My drafts › [Draft Name] |
| Import review, from a schematic | Worlds › [World Name] › Review import |
| Import review, from a design (single or the farm-suggestion wizard) | Designs › [Design Name] › Review import |
| Profile | Profile |
| Admin | Profile › Admin |

The separator is Lucide `chevron-right` at 16 px in `--text-disabled`, `aria-hidden`. The import review follows the route it was reached by: the page takes `origin = ImportOrigin.Design(id, name)` from the design door's handler and none from the schematic door.

---

## World Tabs: Roadmap and Settings

A world has one view of its projects, the **Roadmap**, which is also what it opens to. **Settings** (admins only) is configuration, not a view of the world.

Every project in a world is reachable from the roadmap:

| Where | Which projects |
|-------|----------------|
| TO BUILD | Farms and other work still to build before a goal, as one list; a row with anything gathered says "N / M gathered" under its state |
| Goal panels, "+N more goals" | What the world drains into, with a percentage |
| ON ITS OWN | Unfinished projects with no edge; the note is "N / M gathered" when the project has resources, else its task count |
| PRODUCING | Every finished project that declares a production, with or without an edge; one nothing needs yet reads "supplies nothing right now". Their one home (Q1) |
| DONE | Finished projects that declare nothing and feed nothing: "makes nothing Seam knows of", with **Add what it makes** and **It makes nothing** (admins; the answer is `projects.makes_nothing`, and the row then reads "makes nothing" and keeps only Add what it makes) |
| STOPPED | Decommissioned farms |
| SHELVED (folded shut, at the foot) | Cancelled and archived projects |

**The top half is one list (MCO-725).** TO BUILD has the columns #, Farm, State, Waits on (the shared item under the farm's name), Supplies, Items supplied, Hand list after, and the admin's "gather instead". When the order is total the list is numbered, a first row reads "Before any of them" with the hand list before anything is built, and row 1 says "Start here" on the accent wash; "Hand list after" is the figure after each step. One line under the label says how the farms are ordered (total, partly, unsettled or any order). There is no START HERE card, no THIS WORLD aside and no order panel: they repeated the same farms. The heading's meta is "{n} projects · Minecraft {version}" and "+ New project" is the heading's action ("+ New" on a phone).

Below the graph: **SET BY HAND**, the orders a player chose. A loop the player settled and an ordering the player added are listed together, with "Add ordering" in the panel, and a line under the label says how many orderings come from farm output.

**On a phone** (below 768 px) a card per goal stands in for the supply graph: the goal's state, what farms and hand supply, and its three largest suppliers, then a closing "By hand" node. The graph is drawn from 768 px up.

**Empty world**: the shared world empty state, not a roadmap-specific one. For an admin the heading has no meta line ("0 projects" would say what the cards show), and the two cards stay: "Plan your own project" (no body line; its doors From a schematic, Blank project, Record an existing farm carry no glyph but the + on Blank project; on a phone their notes shorten to "fill it later" and "already built") and "Browse community designs". The New project menu's doors match. A member sees "No projects yet".

**Early world** (projects, but nothing supplies anything yet): ON ITS OWN comes first, and the supply panel has no label, only "No project here supplies another yet, so there is no supply graph to draw. It draws itself when a farm makes something a project needs." (a phone keeps the first sentence). The heading meta is "{n} projects · Minecraft {version}".

*(Until mc-org PR 500, 2026-10-05, the roadmap also had a Table view toggle. It was removed; the graph's TO BUILD list carries the ARIA table roles the table had stood in for.)*

### Why there is no Projects tab (MCO-692, 2026-11-26)

There was one, the Field Log, between Roadmap and Settings until MCO-692. MCO-529 had kept it (2026-10-07) for four things only it had: a resume hero with counters, rows that expanded in place (with "adopt all" chest counts), every project grouped by state including shelved ones, and gathered/required on every active project. The owner then judged it redundant beside the roadmap. The last two moved to the roadmap (the SHELVED section and the per-row "gathered" counts). The resume hero, the expanding rows and adopt-all were let go: counting from chests (MCO-540) does what adopt-all did.

Opening a world on the last-used tab (MCO-587) has no second view to open on now.

---

## Project Page

`/worlds/:worldId/projects/:projectId`. The plan for one project. Top to bottom:

```
[Project Name]                                       [⚙ Settings]
[State]  Location: X, Z   Produces …   Imported from …
[Overall gathered progress]

[What the world's plans ask of this farm]            (a running farm only, MCO-605)

NEXT UP — one move, and a way to ask for another      (hidden while a question is open)
[What I need · edit the list]

Needs attention — the choices the plan can't make for you, largest first
Collect / Gather / Hunt / Loot / Trade / Smelt / Craft / Other — the work list
Small jobs — the short tail, as chips
Worth a farm — demand big enough to build for, with designs to choose from
Prerequisites — farms still to build that this plan waits on
Answered for you — tag choices too small to ask about

Tasks — N / M                                         (collapsed)
```

- **The work list is the page.** It is grouped by what the player does (`ActivityGroup`), and each line is a `WorkRow` with a "Log" strip for counting.
- **"What I need"** replaces the work list in place when the quiet toggle is pressed, and "← Back to the work list" returns. It is the list of targets the player defined: where a resource is added, a quantity changed, or a schematic uploaded. The choice is kept per project in `sessionStorage`, so it survives `#project-content` re-renders but is not stored on the server.
- **A source chain** (`?drill=:itemId`, the "⇄" buttons) replaces `#project-content` with one target's tree and a node picker. It took the place of the production path page.
- **"Report a wrong source"** (MCO-249) is a quiet button below the source chain and in a row's Log strip, never on the collapsed rows. It opens a small form in place (which step, what's wrong, an optional note); the server writes down the plan itself, and the reports wait in a queue on `/admin`, one line per item and chosen source.
- **A resource row's detail** opens in the `#resource-panel` dialog: a slide-over on desktop, a bottom sheet on a phone.
- **Tasks** sit below everything and are collapsed.

*(The project page had Execute and Plan views with a toggle until MCO-481, then a "What I need | How to make it" pill. The pill became the one quiet button above, because two equal tabs said the lists were equal, and they are not.)*

Open (Q2): where adding a resource and changing a quantity live once "What I need" is no longer a lens. The project page design round (MCO-611) answers it. It waits on the state audit (MCO-609) and the tasks audit (MCO-610).

### Project Settings

`/worlds/:worldId/projects/:projectId/settings` holds what changes how a project *behaves* and is set once, and the decisions to set a project aside. The heading is "{Project name} settings" with no subtitle and no "← Back to" link (the breadcrumb ending in Settings is the way back; on a phone the header's lone ← does the same). What a project *is* — name, location — stays inline in its header, where it is read every visit and edited often.

Sections, in order (MCO-732; no index, because there are never more than four):

1. **Chest counts** (storage-tracked, MCO-540).
2. **Shelve project**, only while the project is not shelved. A secondary button, no confirmation: the project leaves the plan and waits under Shelved on the roadmap, and "Take off the shelf" in the header undoes it. It moves the project to SHELVED, from any state that allows it. `POST .../settings/shelve`.
3. **Decommission farm**, only while the project is Done, instead of Shelve. Optional "Why it stopped" (max 200 characters) is stored as `decommission_reason`; the farm moves to Stopped. `POST .../settings/decommission`. Both routes go through the same state-change function as the inline `/meta/state` editor (transition check, demand invalidation, `ProjectStatusChanged`).
4. **Delete project**, the danger zone (admins only).

- A page of its own, not a panel, because more will land there and a project page is already the longest page in the app.
- Open to every world participant, like the inline fields: what is there changes how the project counts, which any member can already do by hand. The danger zone is drawn for admins only, matching the delete route's gate.
- Delete moved here from beside the project name (2026-10-09), one deliberate step further from a stray click.

---

## Settings Pages (Q8)

One stacked page per settings scope, with no tabs and the **danger zone last** (`settingsLayout`, `SettingsIndex.kt`). Direction B of the settings round (MCO-614) is built for world settings (MCO-731):

- **An index of the sections**, drawn only from three sections up: a list in a left column on desktop that marks the section in view (`settings-index.js`, `aria-current`), and none on a phone, where the sections stack (mobile round, 2026-12). Each section is a `settingsSection(id, …)`; the index entry jumps to its id.
- **World settings, in order:** General, Members, Discord, Connected server, then Delete world (the owner only; its index entry is hidden from admins).
- **One Save per section.** General is one form with one Save and one request (`PATCH /worlds/:id/settings/general`): every field is validated before any is written and every failure is reported at once beside its field. The words "Unsaved changes" (amber) show while a field differs from what is stored (`dirty-form.js`); the response is the form again, with "Saved". Nothing sends a request on a keystroke and no toast says "… Updated". The game version keeps its preflight and its own Switch button; Discord keeps Connect and Connected server keeps Generate token. The four per-field routes (`/name`, `/description`, `/farm-scale-threshold`, `/preferred-wood-species`) remain, unused by the page.
- **Members and invitations are one section, Members.** Member rows first (name in mono, then "You · joined 22 Nov 2025" or "Joined 4 Dec 2026", then the role, or the role select and Remove). A pending invitation is a row among them ("Member · invited 2d ago · runs out in 5 days", Cancel invitation); sending one appends its row, cancelling one removes it. Under the rows, an INVITE A PLAYER form; past invitations are a count by its button and the history opens from it. The role select answers "Saved" beside itself, or the refusal.
- No letter avatars: names alone until the player-head issue (MCO-722).

Project settings never has the index: at most four sections, and two of them are mutually exclusive.

---

## Designs (the design library)

`/designs` — top-level, linked from the desktop header and from the world empty state.

**Decided (Q7): the library is called Designs**, settled in the Ideas design round (MCO-613, 2026-10-28). Every user-facing string says design (MCO-641): the object is a *design*, the place is *Designs*, "Share with the community" replaces "Publish to hub". The URLs moved to `/designs` in MCO-642, with no redirect from `/ideas` (nothing outside Seam linked to it). Code identifiers (`Idea*` types, tables, CSS classes, the `idea_imported` event) stay as they are — out of scope for the rename. A design has *materials* (Litematica's word); a project has *resources* to gather — the import review says so once.

*(This said "Until that ships, the app says \"Ideas\"" until 2026-11-29.)*

- **"+ New design" is the heading's primary action**, as the roadmap's "+ New project", and the page's one solid lapis. The pressed category button is lapis as an outline. *(MCO-643 specified a secondary button; the owner made it primary on 2026-12-07, since with no primary the page had no lapis at all.)*
- **Two shelves** (MCO-643): "Yours" (everything you made, private or shared) above "Shared with the community" (shared designs others made). Each shows its first 3 rows and "Show all N" (`?shelf=yours`). A design is a ruled row: name and a muted "Private", "Category · version · by author", a Makes line, "N materials · N items".
- **Search** matches a design's name and the items it makes. Once something is searched the shelves give way to one list: designs that make a matching item first, fastest first, then name matches. **Category** is a row of buttons for the categories that occur. Both live in the URL (`?query=`, `?category=`). There is no filter sidebar: difficulty, rating, version and per-category filters went with it.
- Importing happens on the design's own page, not on a card. Its world select lists only the worlds whose version the design supports, so there is no version-mismatch warning to show.
- Importing creates the project with its resources and no tasks, and lands on the new project's page, or on the batch's next review.

*(This section described import on every card, a version-mismatch modal and two default tasks until 2026-11-27. None of them were built; the compatible-worlds select replaced the modal. It described "a filterable card grid: version filter, search by name or produced resource" until 2026-12-07; the grid had a filter sidebar and searched names and descriptions only.)*

---

## World Empty State

When a world has no projects, the roadmap shows `worldEmptyState`: a world is empty in exactly one way, so it answers in one way. Two equal-weight cards, no dominant CTA:

```
┌───────────────────────┐  ┌───────────────────────┐
│  Plan your own        │  │  Browse community      │
│  project              │  │  designs               │
│                       │  │                        │
│  [the three doors]    │  │  [Open Designs]        │
└───────────────────────┘  └───────────────────────┘
```

The first card carries the same three doors as the "+ New project" menu (from a schematic, blank, record an existing farm), so the empty and populated entry points read as one control.

Both cards: same size, same visual prominence. On mobile: stack vertically, still equal size. Once a world has any projects, this empty state is gone.

---

## Coherence-pass Decisions

Recorded on the Webapp coherence pass project (P-MCO-63, 2026-10-09). Each is the input to the design round that builds it.

### Project state: one vocabulary (Q4)

- **Now:** `ProjectState` has five values: Open, Paused, Done, Shelved, Decommissioned (MCO-579). Open is shown as *planned* or *building* by progress. The labels live in `ProjectStateBadge.kt`.
- **Decided:** one set of labels everywhere, the world tally's words included. Glyphs only where the roadmap needs one in a dense cell. Each state the player can choose gets a visual of its own.

**What a player chooses, and what Seam derives** (MCO-609, 2026-11-29). A player sets a state only for a fact Seam cannot observe. Everything Seam can see, it works out itself.

| Shown as | Stored | Who sets it |
|---|---|---|
| *planned* | one "open" state | Derived: nothing gathered and no task done |
| *building* | the same "open" state | Derived: anything gathered, or any task done (`GetStartedProjectsStep`'s rule) |
| Paused | PAUSED | The player |
| Done | DONE | The player. Seam cannot see the build, and Done makes a farm's output world supply. When everything is gathered and every task is done, Seam says "ready to mark done" and offers it, but never sets it. |
| Decommissioned | DECOMMISSIONED | The player, only from Done, with an optional reason. It means it was built, worked, and stopped. |
| Shelved | SHELVED | The player: not doing this, or out of the way. It replaces Cancelled and Archived. |

- **Why:** PENDING and ACTIVE recorded which way a project came in, not whether anyone had started it. Every import arrives ACTIVE, and nothing moved a project after that. The roadmap already ignored them for "building / planned" (MCO-579). On the owner's worlds, Cancelled had no rows and Archived had one.
- **"Started" and "ready to mark done" each have one definition.** The roadmap's badges, its notes and the project page all read them. A note that says "ready" from tasks alone is wrong whenever there is gathering left.
- **No stage, no type.** `ProjectStage` was frozen at creation (a blank project read IDEA forever), and `ProjectType` was asked once and read only by the Discord embed (gone in MCO-702, column and all). Both go, in mc-org, seam-mod (the Notebook's "Stage:" line) and seam-discord. Nothing replaces them: what a project is for is said by what it makes and needs.
- **Built by:** MCO-579 (the state model and the removal of stage), MCO-702 (the removal of type), MCO-611 (the words and visuals).

### The project header (MCO-735)

One h1 with one meta line: the state badge and location, "Gathered x of y" and "Tasks d of n" as two separate meters (never one number), then what the state says about itself (Done since, Stopped with its reason, "Next up and the roadmap skip it until you resume.", "Left off the roadmap."), Produces and where the project was imported from. Six badges told apart by word and border (planned dashed, building lapis, paused amber outline, done green, decommissioned muted solid, shelved dotted). The buttons are what the state allows: Resume, Mark done (primary, only when ready), Back in use, Take off the shelf. Pause, Shelve and Decommission live in project settings, where each says what it does; their way back stays in the header. One Edit opens name and location as one form in place; a save or a state change refreshes the page.

### Tasks: the work the plan can't know (MCO-610)

Decided 2026-11-29.

- **What a task is.** A task is work the plan can't know about: clearing the site, spawn-proofing, build steps, setting up. It is free text and a checkbox. Gathering belongs in the plan. A task that names items ("Find 20 slimeblocks") is allowed, but nothing turns it into a resource.
- **Progress.** Gathering and tasks are shown side by side and never blended into one number, because items and tasks are different units. Both must be complete before Seam says "ready to mark done".
- **Order.** The player arranges it (MCO-736, decided 2026-12-04). Tasks and the Gathering block are one ordered PLAN panel. A project nobody has arranged reads gathering first, then the tasks in the order they were written; a new task goes to the bottom of the plan. Arrange mode gives every task and the Gathering block up and down buttons (no drag), each press one request, and "Done arranging" leaves it. Ticking a task doesn't move it; done tasks fold into one line ("6 done: …" with Show) outside Arrange. `/api/v1` lists the tasks in the same order with gathering left out. Stored as `action_task.position` (dense per project) and `projects.gathering_position` (how many tasks come before the block).
- **A project with only tasks** is a supported kind of project.
- **Decision (MCO-611, MCO-736):** tasks sit in the plan, not in a section at the foot of the page. Some come before gathering (site prep) and some after (build steps), so the player decides where the Gathering block sits among them. The group subheads inside the block (Comes first, Worth a farm, Collect from farms, Gather/Hunt/Smelt/Craft) are sentence case, because the panel has one uppercase label.

### Quantities count in shulker boxes (Q5)

It is how players think: 100 shulker boxes of sand is a picture of the work, and 150,000 sand is not. One item component draws glyph, name and muted kind (MCO-519, MCO-608).

- **Decided (MCO-608 direction B, built in MCO-707):** a list row says how many boxes to fill, rounded up ("172 sb"); where you log, the count is exact ("29 sb 22 st 7"); a sum is a plain count ("127,577"); stacks follow the item, and an unknown stack size is a plain count. The rules are in docs-product's Work Row section.
- *(Said "Seam has no stack-size data" and left plain counts open until 2026-12-04. MCO-706 added `minecraft_items.max_stack_size`.)*

### Destructive actions: three tiers (Q6)

- **Type the name** for a project, world, account or idea.
- **A modal whose button names the verb** for anything with children.
- **An undo toast** for reversible row actions.

Project delete has already moved into project settings. How each tier is built is docs-htmx's ("Destructive actions: three tiers").

**As built (MCO-615, 2026-12-04):**

| Tier | Actions |
|------|---------|
| 1 · type the name | Delete world (settings, and admin), Delete project (project settings), Delete account (type your Minecraft username) |
| 2 · button names the verb | Remove member · Cancel invitation ("Keep invitation" backs out) · Revoke token · Disconnect Discord channel · Decline invitation · Remove ordering · Delete task · Use chest counts (typed counts are lost) · Replace resources (schematic upload, its own form modal) |
| 3 · undo toast | Remove a target (the plan table's × and the panel's Remove) · Remove a production rate · Clear a plan choice · Dismiss a farm suggestion |
| none | Accept invitation; Ignore ⊘, Restore, "Revert those N" and the source picker's Change, which are reversible in place or are undos themselves; "Answer these N" already had its undo toast |

Why two of them sit where they do: a task's undo could not put it back in place, because tasks list in creation order and a re-created task goes last, so it asks first. A removed ordering answers with a full reload, which would take the toast with it.

The design pages keep their own confirms (idea delete, "Edit this design", comment delete, draft Discard and Cancel editing). They moved to the Idea System Overhaul with MCO-640.

### Profile (MCO-734)

`/profile` is headed by the username alone: no "'s Profile", no subtitle. Sections in order: **Your worlds** (a row per world the player is in: name linking to its roadmap, "30 projects · 2 members", and their role on the right; no avatars; with none, "You are not in any world yet." and a link to Worlds; pending invitations are not repeated, they live on the Worlds page), **Admin** (superadmins only), **Sign out** ("Sign out on this device"), **Delete account** last.

### Admin (Q9)

`/admin` is linked from Profile for superadmins. Its sections: Reported files (MCO-780), Reported sources (MCO-249), Users, Worlds. The buttons that do nothing are removed until they work (MCO-619). Today nothing links to it.

### Components (Q10)

The shared helpers (buttons, modal, empty state, section heading) are adopted by a mechanical sweep (MCO-606) before the first design is ported, so every port goes through one path. See docs-frontend for what is adopted today.

---

## Progressive Disclosure Model

| Feature | How reached | Hidden from users who don't need it |
|---------|-------------|--------------------------------------|
| "What I need" | The quiet toggle on the project page | ✓ The work list opens first |
| Source chain | "⇄" on a row, or a source chip | ✓ Only when a player wants to change a source |
| Answered for you | Below the work list | ✓ Small choices are made for you, and listed after the work |
| Tasks | Below the plan, collapsed | ✓ Collapsed by default |
| Roadmap | What a world opens on; first world tab | ✗ It is the world's home |
| Shelved projects | SHELVED at the foot of the roadmap, folded | ✓ Folded shut; the count is always shown |
| Designs | Desktop header + world empty state | ✓ The empty state disappears once projects exist |
