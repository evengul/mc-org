package app.mcorg.test.postgres

import app.mcorg.config.CacheManager

/**
 * Runs [block] while the ban lookup cannot answer: `global_user_roles` is renamed away, so
 * `IsUserBannedStep` gets a real `DatabaseError` from PostgreSQL, and is put back afterwards.
 *
 * The container is shared by every test class in the fork, so this is safe only because classes
 * run one after another there. Do not use it if JUnit's parallel class execution is turned on.
 * The container is also reused across runs (`withReuse`), so a run killed inside [block] would
 * leave the table renamed; the first statement puts it back in that case.
 *
 * A real failure rather than `mockkObject(IsUserBannedStep)`: `unmockkObject` did not restore that
 * object here, and the stub leaked into the next test (MCO-275).
 *
 * [CacheManager.bannedUsers] is process-wide while user ids repeat between test classes, so the
 * user's cached answer, which may belong to another class's user with the same id, is dropped first.
 */
suspend fun <T> withBrokenBanLookup(userId: Int, block: suspend () -> T): T {
    restoreBanLookup()
    CacheManager.bannedUsers.invalidate(userId)
    DatabaseTestExtension.executeSQL("ALTER TABLE global_user_roles RENAME TO $BROKEN")
    try {
        return block()
    } finally {
        restoreBanLookup()
    }
}

private const val BROKEN = "global_user_roles_unavailable"

private fun restoreBanLookup() = DatabaseTestExtension.executeSQL(
    """
    DO $$ BEGIN
        IF to_regclass('public.$BROKEN') IS NOT NULL AND to_regclass('public.global_user_roles') IS NULL THEN
            ALTER TABLE $BROKEN RENAME TO global_user_roles;
        END IF;
    END $$
    """.trimIndent()
)
