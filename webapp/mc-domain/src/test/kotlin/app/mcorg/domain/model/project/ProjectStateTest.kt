package app.mcorg.domain.model.project

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProjectStateTest {

    @Test
    fun `open can pause, finish or shelve`() {
        assertEquals(
            setOf(ProjectState.PAUSED, ProjectState.DONE, ProjectState.SHELVED),
            ProjectState.OPEN.allowedTransitions(),
        )
    }

    @Test
    fun `paused can resume or shelve, not finish`() {
        assertTrue(ProjectState.PAUSED.canTransitionTo(ProjectState.OPEN))
        assertTrue(ProjectState.PAUSED.canTransitionTo(ProjectState.SHELVED))
        assertFalse(ProjectState.PAUSED.canTransitionTo(ProjectState.DONE))
    }

    @Test
    fun `done can reopen, shelve or decommission`() {
        assertTrue(ProjectState.DONE.canTransitionTo(ProjectState.OPEN))
        assertTrue(ProjectState.DONE.canTransitionTo(ProjectState.SHELVED))
        assertTrue(ProjectState.DONE.canTransitionTo(ProjectState.DECOMMISSIONED))
        assertFalse(ProjectState.DONE.canTransitionTo(ProjectState.PAUSED))
    }

    @Test
    fun `shelved can only come back to open`() {
        assertEquals(setOf(ProjectState.OPEN), ProjectState.SHELVED.allowedTransitions())
    }

    @Test
    fun `decommissioned can come back online or be shelved`() {
        assertTrue(ProjectState.DECOMMISSIONED.canTransitionTo(ProjectState.DONE))
        assertTrue(ProjectState.DECOMMISSIONED.canTransitionTo(ProjectState.SHELVED))
        assertFalse(ProjectState.DECOMMISSIONED.canTransitionTo(ProjectState.OPEN))
    }

    @Test
    fun `only a done project can be decommissioned, because it means this was built`() {
        assertEquals(
            listOf(ProjectState.DONE),
            ProjectState.entries.filter { it.canTransitionTo(ProjectState.DECOMMISSIONED) },
        )
    }

    @Test
    fun `no state can transition to itself`() {
        ProjectState.entries.forEach { state ->
            assertFalse(state.canTransitionTo(state), "$state should not transition to itself")
        }
    }

    @Test
    fun `terminal states are done, shelved and decommissioned`() {
        assertEquals(
            setOf(ProjectState.DONE, ProjectState.SHELVED, ProjectState.DECOMMISSIONED),
            ProjectState.entries.filter { it.isTerminal }.toSet(),
        )
    }

    @Test
    fun `an open project is planned until it has started, then building`() {
        assertEquals(ProjectPhase.PLANNED, ProjectPhase.of(ProjectState.OPEN, started = false))
        assertEquals(ProjectPhase.BUILDING, ProjectPhase.of(ProjectState.OPEN, started = true))
    }

    @Test
    fun `a declared state reads as itself whatever the progress`() {
        assertEquals(ProjectPhase.PAUSED, ProjectPhase.of(ProjectState.PAUSED, started = true))
        assertEquals(ProjectPhase.PAUSED, ProjectPhase.of(ProjectState.PAUSED, started = false))
        assertEquals(ProjectPhase.DONE, ProjectPhase.of(ProjectState.DONE, started = false))
        assertEquals(ProjectPhase.SHELVED, ProjectPhase.of(ProjectState.SHELVED, started = true))
        assertEquals(ProjectPhase.DECOMMISSIONED, ProjectPhase.of(ProjectState.DECOMMISSIONED, started = false))
    }
}
