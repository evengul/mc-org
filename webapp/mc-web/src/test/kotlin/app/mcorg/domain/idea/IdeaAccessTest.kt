package app.mcorg.domain.idea

import app.mcorg.domain.model.idea.IdeaVisibility
import app.mcorg.test.fixtures.TestDataFactory
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IdeaAccessTest {

    @Test
    fun `a stored visibility reads as its enum value`() {
        assertEquals(IdeaVisibility.PUBLIC, ideaVisibilityOf("PUBLIC"))
        assertEquals(IdeaVisibility.PRIVATE, ideaVisibilityOf("PRIVATE"))
    }

    /** IdeaVisibilityPlugin used to compare strings, so an unknown value counted as not public. */
    @Test
    fun `an unknown stored visibility fails closed, visible only to its creator and superadmins`() {
        val visibility = ideaVisibilityOf("UNLISTED")
        val creator = TestDataFactory.createTestTokenProfile(id = 1)
        val stranger = TestDataFactory.createTestTokenProfile(id = 2)
        val superAdmin = TestDataFactory.createTestTokenProfile(id = 3, roles = listOf("superadmin"))

        assertTrue(visibility.isVisibleTo(creator, createdBy = 1, sharedWithViewer = false))
        assertTrue(visibility.isVisibleTo(superAdmin, createdBy = 1, sharedWithViewer = false))
        assertFalse(visibility.isVisibleTo(stranger, createdBy = 1, sharedWithViewer = false))
    }

    /** MCO-691: no viewer is someone not signed in, and they see what is shared and nothing else. */
    @Test
    fun `with no viewer only a shared design is visible`() {
        assertTrue(IdeaVisibility.PUBLIC.isVisibleTo(null, createdBy = 1, sharedWithViewer = false))
        assertFalse(IdeaVisibility.PRIVATE.isVisibleTo(null, createdBy = 1, sharedWithViewer = false))
        assertFalse(ideaVisibilityOf("UNLISTED").isVisibleTo(null, createdBy = 1, sharedWithViewer = false))
    }

    /** MCO-774: a world share reaches a signed-in member, never a signed-out visitor. */
    @Test
    fun `a private design shared with the viewer's world is visible to them`() {
        val member = TestDataFactory.createTestTokenProfile(id = 2)

        assertTrue(IdeaVisibility.PRIVATE.isVisibleTo(member, createdBy = 1, sharedWithViewer = true))
        assertFalse(IdeaVisibility.PRIVATE.isVisibleTo(member, createdBy = 1, sharedWithViewer = false))
    }

    @Test
    fun `a world share never opens a design to someone not signed in`() {
        assertFalse(IdeaVisibility.PRIVATE.isVisibleTo(null, createdBy = 1, sharedWithViewer = true))
    }
}
