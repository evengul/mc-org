package app.mcorg.domain.model.admin

import java.time.ZonedDateTime
import kotlin.test.Test
import kotlin.test.assertEquals

class ManagedUserTest {
    private fun user(roles: Set<String>, banned: Boolean = false) =
        ManagedUser(1, "Mossbottom", "Mossbottom", roles, banned, ZonedDateTime.now())

    @Test
    fun `a ban outranks every role`() {
        assertEquals(ManagedUserStatus.BANNED, user(setOf("superadmin", "idea_reviewer"), banned = true).status)
    }

    @Test
    fun `a superadmin who also reviews reads Superadmin`() {
        assertEquals(ManagedUserStatus.SUPERADMIN, user(setOf("idea_reviewer", "superadmin")).status)
    }

    @Test
    fun `the reviewer role reads Reviewer, and nothing reads Member`() {
        assertEquals(ManagedUserStatus.REVIEWER, user(setOf("idea_reviewer")).status)
        assertEquals(ManagedUserStatus.MEMBER, user(emptySet()).status)
        assertEquals(ManagedUserStatus.MEMBER, user(setOf("demo_user")).status)
    }
}
