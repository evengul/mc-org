---
name: docs-business
description: Business rules and domain workflows for MC-ORG. Use when implementing business logic, checking role permissions, understanding project stage transitions, invitation workflow, task rules, or cascade effects.
user-invocable: false
---

# Business Rules Reference

Domain rules, workflows, and constraints for MC-ORG.

---

## Business Rules Quick Reference

| Rule | Where Enforced |
|------|----------------|
| No circular project dependencies | `GetAvailableProjectDependenciesStep` (recursive SQL excludes cycle-forming candidates from the picker) |
| Only ADMIN+ can invite users | `WorldAdminPlugin` |
| Demo users are refused everything but sign-out in production (demo sign-in 404s there; TEST and Local are open) | `DemoUserPlugin`, and the demo gate in `ApiBearerAuthPlugin.kt` |
| BANNED users have no world access | `BannedPlugin` |
| Task assignment requires world membership | Validation step |
| No cross-world dependencies | Validation step |
| All worlds private by default | Invitation-only |
| Global admins bypass world membership checks | `AuthPlugin` |
| idea_id → SET NULL on idea delete (not cascade) | DB schema |

---

## Role Hierarchy

| Role | Level | Capabilities |
|------|-------|-------------|
| OWNER | 0 | Full control, can delete world, cannot transfer |
| ADMIN | 10 | Invite users (Member/Admin roles), the world-level settings that are hard to undo (switching the version, deleting the world) |
| MEMBER | 100 | Anything inside any project — edit, change state, productions, modes — and most things in the world |
| BANNED | 1000 | No access, can be re-invited |

Lower level number = higher authority. Check: `role.isHigherThanOrEqualTo(Role.ADMIN)`

**Admin is for the real hard stuff, not for project work** (Even, 2026-10-07). Gate a route with
`WorldAdminPlugin` only when the action is world-level and hard to reverse; inside a project,
members can do what admins can. Don't hide a project control from members either — a route that
lets members through behind a panel that only draws its controls for admins is the same gate.
*(The MEMBER row said "Create/edit own projects" until 2026-10-07. The name, state and location
editors and the schematic upload were admin-only until MCO-626, 2026-12-03.)* What
`isWorldAdmin` still decides on the project page is world-level: a farm-suggestion dismissal
overrides the world's farm-scale threshold, and importing a design creates a project.
**Creating a project** stays admin-only (the create, schematic, farm and design-import routes),
gated by `WorldAdminPlugin` at the route; `WorldAdminGatesIT` mounts the real routing to pin both
sides of the line.

---

## Project Lifecycle (State)

There is no stage (removed in MCO-579; the `stage` column and `project_stage_changes` table were dropped
in V2_92_0). A project has one stored state, and
"planned" versus "building" is derived:

```
OPEN / PAUSED / DONE / SHELVED / DECOMMISSIONED
```

- **OPEN** reads as *planned* until anything is collected (`resource_gathering_progress.collected > 0`) or any
  task is done, then *building*. The rule lives in `ProjectPhase.of(state, started)` and is computed in SQL
  as `started` (see `GetProjectByIdStep`, `GetProjectListStep`, `GetStartedProjectsStep`).
- Transitions are restricted — `ProjectState.allowedTransitions()` is the state machine
  (OPEN → PAUSED/DONE/SHELVED; SHELVED → OPEN only)
- DONE, SHELVED, DECOMMISSIONED are terminal (`isTerminal`)
- **DONE means producing.** Only a DONE project's productions count as world supply. Seam never sets DONE itself.
- **SHELVED** replaced Cancelled and Archived (migration V2_88_0).
- **DECOMMISSIONED** (MCO-541) = built, worked, stopped supplying (moved base, a version broke
  the farm). Reachable only from DONE; returns to DONE without re-import. Supplies nothing and
  blocks nothing; records an optional reason and date.
- The webhook and `/api/v1` still spell OPEN as `ACTIVE` and SHELVED as `ARCHIVED` (`wireName()`,
  `legacyApiState()`) until seam-discord and seam-mod are updated.

---

## Task Rules

**ItemTask** (material collection):
- Has `List<ItemRequirement>` — each with `itemId`, `quantityRequired`, `quantityDone`
- "Complete" when all item requirements have `quantityDone >= quantityRequired`
- Example: "Collect 64 stacks of stone"

**ActionTask** (work step):
- Binary `completed: Boolean`
- Example: "Place foundation blocks"

Both have: `priority (CRITICAL/NORMAL/NICE_TO_HAVE)`, `assignedTo`, audit fields.

---

## Dependency Rules

- Projects can depend on other projects within the same world only
- No circular dependencies — prevented at selection time: `GetAvailableProjectDependenciesStep`
  excludes any project already in the dependency chain (or reverse chain) via recursive SQL,
  so cycle-forming options are never offered
- Deleting a project removes all its dependency records (both as dependent and as dependency)

---

## Invitation Workflow

```
PENDING → ACCEPTED → Creates world_member entry, sends notification to inviter
        → DECLINED → Sends rejection notification
        → CANCELLED → Inviter cancelled before response
```

- Only ADMIN+ can send invitations
- One invitation per user per world at a time
- Role assigned at invitation time (MEMBER or ADMIN only — not OWNER)
- If user is already BANNED: allow re-invite to restore access

---

## Notification Types

| Type | Trigger |
|------|---------|
| `INVITE_RECEIVED` | Invitation sent to user |
| `INVITE_ACCEPTED` | Invitee accepted |
| `INVITE_DECLINED` | Invitee declined |
| `PROJECT_COMPLETED` | Project moved to DONE state |
| `TASK_ASSIGNED` | Task assigned to user |
| `DEPENDENCY_READY` | Blocking dependency completed (planned) |
| `ROLE_CHANGED` | User's world role changed |

Notifications persist even if related entity is deleted. Read/unread state tracked per user.

---

## What Happens When...

**Project is deleted:**
- All item_tasks + action_tasks deleted (CASCADE)
- All project_dependencies records deleted
- All project_locations deleted
- idea_id link on other projects: unaffected
- Cannot be undone (no soft delete)

**Idea is deleted:**
- Projects with `idea_id` → set to NULL (ON DELETE SET NULL)
- Projects remain intact

**User removed from world:**
- `world_members` record deleted → immediate access loss
- Task assignments removed
- Projects/tasks created by user remain (audit trail preserved)
- User receives `ROLE_CHANGED` notification

**Circular dependency attempt:**
- Not possible through the UI — the dependency picker only lists projects returned by
  `GetAvailableProjectDependenciesStep`, which excludes cycle-forming candidates in SQL

**Non-member tries to access world:**
- `WorldParamPlugin` checks `world_members` table
- Returns 403 Forbidden
- Exception: global admins (`isSuperAdmin`) bypass this check

---

## Ideas System

- Ideas are **global** (not world-specific)
- Projects can reference their source idea via `ideaId`
- Importing an idea creates a new project with idea data pre-filled
- Category determines which custom `categoryData` fields are available (JSONB)
- Categories (`IdeaCategory`): BUILD, FARM, STORAGE, CART_TECH, TNT, SLIMESTONE, OTHER
- Difficulty (`IdeaDifficulty`): START_OF_GAME, MID_GAME, END_GAME,
  TECHNICAL_UNDERSTANDING_RECOMMENDED, TECHNICAL_UNDERSTANDING_REQUIRED
