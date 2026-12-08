package app.mcorg.test.postgres

import app.mcorg.config.CacheManager

/**
 * Runs [block] while the ban lookup cannot answer: `global_user_roles` is renamed away, so
 * `IsUserBannedStep` gets a real `DatabaseError` from PostgreSQL, and is put back afterwards.
 *
 * A real failure rather than `mockkObject(IsUserBannedStep)`: `unmockkObject` did not restore that
 * object here, and the stub leaked into the next test (MCO-275).
 *
 * [CacheManager.globalRoles] is process-wide while user ids repeat between test classes, so the
 * user's cached answer, which may belong to another class's user with the same id, is dropped first.
 */
suspend fun <T> withBrokenBanLookup(userId: Int, block: suspend () -> T): T {
    CacheManager.globalRoles.invalidate(userId)
    return withUnreadableTable("global_user_roles", block)
}

/**
 * Runs [block] while [table] cannot be read: it is renamed away, so any query against it gets a
 * real `DatabaseError` from PostgreSQL, and it is put back afterwards.
 *
 * The container is shared by every test class in the fork, so this is safe only because classes
 * run one after another there. Do not use it if JUnit's parallel class execution is turned on.
 * The container is also reused across runs (`withReuse`), so a run killed inside [block] would
 * leave the table renamed; the first statement puts it back in that case.
 */
suspend fun <T> withUnreadableTable(table: String, block: suspend () -> T): T {
    require(table.matches(Regex("[a-z_]+"))) { "not a plain table name: $table" }
    restoreTable(table)
    DatabaseTestExtension.executeSQL("ALTER TABLE $table RENAME TO ${table}$BROKEN_SUFFIX")
    try {
        return block()
    } finally {
        restoreTable(table)
    }
}

private const val BROKEN_SUFFIX = "_unavailable"

private fun restoreTable(table: String) = DatabaseTestExtension.executeSQL(
    """
    DO $$ BEGIN
        IF to_regclass('public.${table}$BROKEN_SUFFIX') IS NOT NULL AND to_regclass('public.$table') IS NULL THEN
            ALTER TABLE ${table}$BROKEN_SUFFIX RENAME TO $table;
        END IF;
    END $$
    """.trimIndent()
)
