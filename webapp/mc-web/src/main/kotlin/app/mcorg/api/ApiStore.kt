package app.mcorg.api

import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.TransactionConnection
import app.mcorg.pipeline.failure.AppFailure
import app.mcorg.pipeline.getOrElse
import java.sql.ResultSet
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

// ── api_token ────────────────────────────────────────────────────────────────

data class CreateApiTokenInput(
    val userId: Int,
    val tokenHash: String,
    val name: String?,
)

/**
 * Persists a new bearer token (its hash only), expiring [ApiCrypto.TOKEN_IDLE_LIFETIME_DAYS] from
 * now. There is no way to mint a token that never expires (MCO-273). Returns affected-row count.
 */
object CreateApiTokenStep : Step<CreateApiTokenInput, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: CreateApiTokenInput) =
        DatabaseSteps.update<CreateApiTokenInput>(
            sql = SafeSQL.insert(
                """
                INSERT INTO api_token (user_id, token_hash, name, expires_at)
                VALUES (?, ?, ?, CURRENT_TIMESTAMP + make_interval(days => ?))
                """.trimIndent()
            ),
            parameterSetter = { st, i ->
                st.setInt(1, i.userId)
                st.setString(2, i.tokenHash)
                if (i.name != null) st.setString(3, i.name) else st.setNull(3, java.sql.Types.VARCHAR)
                st.setInt(4, ApiCrypto.TOKEN_IDLE_LIFETIME_DAYS)
            },
        ).process(input)
}

/**
 * Resolves the user behind a live bearer token by its hash: not revoked and not past expiry.
 * Fails with [AppFailure.DatabaseError.NotFound] when no live token matches.
 */
object LookupApiTokenUserStep : Step<String, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: String): Result<AppFailure.DatabaseError, Int> =
        DatabaseSteps.query<String, Int?>(
            sql = SafeSQL.select(
                """
                SELECT user_id
                FROM api_token
                WHERE token_hash = ?
                  AND revoked_at IS NULL
                  AND expires_at > CURRENT_TIMESTAMP
                """.trimIndent()
            ),
            parameterSetter = { st, hash -> st.setString(1, hash) },
            resultMapper = { if (it.next()) it.getInt("user_id") else null },
        ).process(input).flatMap {
            if (it == null) Result.failure(AppFailure.DatabaseError.NotFound) else Result.success(it)
        }
}

/**
 * Best-effort bump on a successful auth: stamps `last_used_at` and slides `expires_at` to
 * [ApiCrypto.TOKEN_IDLE_LIFETIME_DAYS] from now, so an install in use never expires.
 *
 * Only a live token slides. The caller has just resolved it as live, but the guard keeps this step
 * from resurrecting a token revoked or expired in between, or by any future caller.
 */
object TouchApiTokenStep : Step<String, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: String) =
        DatabaseSteps.update<String>(
            sql = SafeSQL.update(
                """
                UPDATE api_token
                SET last_used_at = CURRENT_TIMESTAMP,
                    expires_at = CURRENT_TIMESTAMP + make_interval(days => ?)
                WHERE token_hash = ? AND revoked_at IS NULL AND expires_at > CURRENT_TIMESTAMP
                """.trimIndent()
            ),
            parameterSetter = { st, hash ->
                st.setInt(1, ApiCrypto.TOKEN_IDLE_LIFETIME_DAYS)
                st.setString(2, hash)
            },
        ).process(input)
}

/** Revokes a live token by its hash. Returns affected-row count (0 if already revoked/absent). */
object RevokeApiTokenStep : Step<String, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: String) =
        DatabaseSteps.update<String>(
            sql = SafeSQL.update(
                "UPDATE api_token SET revoked_at = CURRENT_TIMESTAMP WHERE token_hash = ? AND revoked_at IS NULL"
            ),
            parameterSetter = { st, hash -> st.setString(1, hash) },
        ).process(input)
}

/** Whether a user holds the demo role (mirrors the web app's demo-user detection). */
object IsDemoUserStep : Step<Int, AppFailure.DatabaseError, Boolean> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, Boolean> =
        DatabaseSteps.query<Int, Boolean>(
            sql = SafeSQL.select("SELECT 1 FROM global_user_roles WHERE user_id = ? AND role = 'demo_user'"),
            parameterSetter = { st, id -> st.setInt(1, id) },
            resultMapper = { it.next() },
        ).process(input)
}

/** Minecraft username for a user id, used for event attribution and the poll response. */
object GetUsernameByIdStep : Step<Int, AppFailure.DatabaseError, String> {
    override suspend fun process(input: Int): Result<AppFailure.DatabaseError, String> =
        DatabaseSteps.query<Int, String?>(
            sql = SafeSQL.select("SELECT username FROM minecraft_profiles WHERE user_id = ?"),
            parameterSetter = { st, id -> st.setInt(1, id) },
            resultMapper = { if (it.next()) it.getString("username") else null },
        ).process(input).flatMap {
            if (it == null) Result.failure(AppFailure.DatabaseError.NotFound) else Result.success(it)
        }
}

// ── device_code ──────────────────────────────────────────────────────────────

data class CreateDeviceCodeInput(
    val deviceCode: String,
    val userCode: String,
    val expiresAt: Instant,
    val intervalSeconds: Int,
)

object CreateDeviceCodeStep : Step<CreateDeviceCodeInput, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: CreateDeviceCodeInput) =
        DatabaseSteps.update<CreateDeviceCodeInput>(
            sql = SafeSQL.insert(
                """
                INSERT INTO device_code (device_code, user_code, status, expires_at, interval_seconds)
                VALUES (?, ?, 'pending', ?, ?)
                """.trimIndent()
            ),
            parameterSetter = { st, i ->
                st.setString(1, i.deviceCode)
                st.setString(2, i.userCode)
                st.setObject(3, OffsetDateTime.ofInstant(i.expiresAt, ZoneOffset.UTC))
                st.setInt(4, i.intervalSeconds)
            },
        ).process(input)
}

/**
 * Deletes device codes that expired more than [DEVICE_CODE_RETENTION] ago (MCO-274). Run on every
 * create, so the table is bounded by the create rate limit rather than growing forever: nothing
 * else ever removes a row, and the endpoint that inserts them is unauthenticated.
 *
 * Not at the moment of expiry, because the /link page tells a player their code "has expired"
 * only while the row exists; once it is gone the same code reads as one they mistyped.
 */
object DeleteStaleDeviceCodesStep : Step<Unit, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: Unit) =
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.delete("DELETE FROM device_code WHERE expires_at < ?"),
            parameterSetter = { st, _ ->
                val cutoff = Instant.now().minus(DEVICE_CODE_RETENTION)
                st.setObject(1, OffsetDateTime.ofInstant(cutoff, ZoneOffset.UTC))
            },
        ).process(input)
}

/** How long an expired device code is kept so /link can still say it expired. */
val DEVICE_CODE_RETENTION: Duration = Duration.ofDays(1)

/** Row used by the browser /link approval flow (looked up by the user-typed code). */
data class DeviceCodeApprovalRow(val id: Long, val status: String, val expiresAt: Instant)

object GetDeviceCodeByUserCodeStep : Step<String, AppFailure.DatabaseError, DeviceCodeApprovalRow> {
    override suspend fun process(input: String): Result<AppFailure.DatabaseError, DeviceCodeApprovalRow> =
        DatabaseSteps.query<String, DeviceCodeApprovalRow?>(
            sql = SafeSQL.select(
                "SELECT id, status, expires_at FROM device_code WHERE user_code = ?"
            ),
            parameterSetter = { st, code -> st.setString(1, code) },
            resultMapper = {
                if (it.next()) DeviceCodeApprovalRow(
                    id = it.getLong("id"),
                    status = it.getString("status"),
                    expiresAt = it.getTimestamp("expires_at").toInstant(),
                ) else null
            },
        ).process(input).flatMap {
            if (it == null) Result.failure(AppFailure.DatabaseError.NotFound) else Result.success(it)
        }
}

data class ApproveDeviceCodeInput(val userCode: String, val userId: Int)

/** Binds a pending, unexpired code to the approving user. Returns affected-row count. */
object ApproveDeviceCodeStep : Step<ApproveDeviceCodeInput, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: ApproveDeviceCodeInput) =
        DatabaseSteps.update<ApproveDeviceCodeInput>(
            sql = SafeSQL.update(
                """
                UPDATE device_code
                SET status = 'approved', user_id = ?
                WHERE user_code = ? AND status = 'pending' AND expires_at > CURRENT_TIMESTAMP
                """.trimIndent()
            ),
            parameterSetter = { st, i ->
                st.setInt(1, i.userId)
                st.setString(2, i.userCode)
            },
        ).process(input)
}

/** Full row used by the mod poll endpoint (looked up by the opaque device code). */
data class DeviceCodePollRow(
    val id: Long,
    val userId: Int?,
    val status: String,
    val expiresAt: Instant,
    val intervalSeconds: Int,
    val lastPolledAt: Instant?,
    val tokenIssued: Boolean,
)

object GetDeviceCodeForPollStep : Step<String, AppFailure.DatabaseError, DeviceCodePollRow> {
    override suspend fun process(input: String): Result<AppFailure.DatabaseError, DeviceCodePollRow> =
        DatabaseSteps.query<String, DeviceCodePollRow?>(
            sql = SafeSQL.select(
                """
                SELECT id, user_id, status, expires_at, interval_seconds, last_polled_at, token_issued
                FROM device_code
                WHERE device_code = ?
                """.trimIndent()
            ),
            parameterSetter = { st, code -> st.setString(1, code) },
            resultMapper = {
                if (it.next()) {
                    val uid = it.getInt("user_id")
                    DeviceCodePollRow(
                        id = it.getLong("id"),
                        userId = if (it.wasNull()) null else uid,
                        status = it.getString("status"),
                        expiresAt = it.getTimestamp("expires_at").toInstant(),
                        intervalSeconds = it.getInt("interval_seconds"),
                        lastPolledAt = it.getTimestamp("last_polled_at")?.toInstant(),
                        tokenIssued = it.getBoolean("token_issued"),
                    )
                } else null
            },
        ).process(input).flatMap {
            if (it == null) Result.failure(AppFailure.DatabaseError.NotFound) else Result.success(it)
        }
}

/** Stamps last_polled_at for slow_down enforcement. */
object TouchDeviceCodePolledStep : Step<String, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: String) =
        DatabaseSteps.update<String>(
            sql = SafeSQL.update("UPDATE device_code SET last_polled_at = CURRENT_TIMESTAMP WHERE device_code = ?"),
            parameterSetter = { st, code -> st.setString(1, code) },
        ).process(input)
}

/** Marks a code expired (lazy expiry on poll). */
object ExpireDeviceCodeStep : Step<String, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: String) =
        DatabaseSteps.update<String>(
            sql = SafeSQL.update("UPDATE device_code SET status = 'expired' WHERE device_code = ?"),
            parameterSetter = { st, code -> st.setString(1, code) },
        ).process(input)
}

/**
 * Atomically claims the one-time token issuance for an approved code. Returns 1 exactly once (the
 * winning poll), 0 on every subsequent call — so a device code mints its token only once.
 */
object ClaimDeviceCodeTokenStep : Step<String, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: String) =
        DatabaseSteps.update<String>(
            sql = SafeSQL.update(
                "UPDATE device_code SET token_issued = TRUE WHERE device_code = ? AND status = 'approved' AND token_issued = FALSE"
            ),
            parameterSetter = { st, code -> st.setString(1, code) },
        ).process(input)
}

// ── container_tags ───────────────────────────────────────────────────────────

/**
 * A tagged container as the API renders it. [taggedByName] is the tagger's Minecraft username
 * (null when the profile is gone); [lastSeenAt] and [state] are the reporter's to write.
 */
data class ContainerTagRow(
    val id: Long,
    val projectId: Int,
    val dimension: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val groupKey: String,
    val kind: String,
    val taggedByName: String?,
    val taggedAt: Instant,
    val lastSeenAt: Instant?,
    val state: String,
    /** Who has it, when [state] is `in_transit`. */
    val carriedBy: Carrier? = null,
    /** `placed`, `in_container`, `carried` or `ender_chest` (MCO-873). */
    val locationKind: String = LOCATION_PLACED,
    /** The reporter has written this tag's id onto the container. */
    val stamped: Boolean = false,
) {
    /** In their ender chest rather than on them (MCO-628). */
    val inEnderChest: Boolean get() = locationKind == LOCATION_ENDER_CHEST
}

private fun ResultSet.mapToContainerTag() = ContainerTagRow(
    id = getLong("id"),
    projectId = getInt("project_id"),
    dimension = getString("dimension"),
    x = getInt("x"),
    y = getInt("y"),
    z = getInt("z"),
    groupKey = getString("group_key"),
    kind = getString("kind"),
    taggedByName = getString("tagged_by_name"),
    taggedAt = getTimestamp("tagged_at").toInstant(),
    lastSeenAt = getTimestamp("last_seen_at")?.toInstant(),
    state = getString("state"),
    carriedBy = getObject("carried_by_uuid", UUID::class.java)?.let { Carrier(it, getString("carried_by_name")) },
    locationKind = locationKindOf(getString("location_kind"), getString("state"), getString("carried_in")),
    stamped = getBoolean("stamped"),
)

/**
 * The stored location, except for a box written `in_transit` by an app from before V2_119_0, which
 * wrote `carried_in` and not `location_kind`. Only rows from the minutes between that migration and
 * the app swap look like this, and the next push that names the box writes both.
 */
private fun locationKindOf(stored: String, state: String, carriedIn: String?): String =
    if (state == CONTAINER_STATE_IN_TRANSIT && stored != LOCATION_CARRIED && stored != LOCATION_ENDER_CHEST) {
        if (carriedIn == CARRIED_IN_ENDER_CHEST) LOCATION_ENDER_CHEST else LOCATION_CARRIED
    } else {
        stored
    }

private const val CONTAINER_TAG_COLUMNS =
    "ct.id, ct.project_id, ct.dimension, ct.x, ct.y, ct.z, ct.group_key, ct.kind, " +
        "ct.tagged_at, ct.last_seen_at, ct.state, ct.carried_by_uuid, ct.carried_by_name, " +
        "ct.location_kind, ct.carried_in, ct.stamped, mp.username AS tagged_by_name"

/** Every tagged container in a world, oldest first. */
object ListContainerTagsStep : Step<Int, AppFailure.DatabaseError, List<ContainerTagRow>> {
    override suspend fun process(input: Int) =
        DatabaseSteps.query<Int, List<ContainerTagRow>>(
            sql = SafeSQL.select(
                """
                SELECT $CONTAINER_TAG_COLUMNS
                FROM container_tags ct
                LEFT JOIN minecraft_profiles mp ON mp.user_id = ct.tagged_by
                WHERE ct.world_id = ?
                ORDER BY ct.tagged_at, ct.id
                """.trimIndent()
            ),
            parameterSetter = { st, worldId -> st.setInt(1, worldId) },
            resultMapper = { rs -> buildList { while (rs.next()) add(rs.mapToContainerTag()) } },
        ).process(input)
}

/** Addresses one tag within its world, so a member of world A cannot reach world B's rows. */
data class ContainerTagKey(val worldId: Int, val id: Long)

data class UpsertContainerTagInput(
    val worldId: Int,
    val projectId: Int,
    val dimension: String,
    val x: Int,
    val y: Int,
    val z: Int,
    val groupKey: String,
    val kind: String,
    val taggedBy: Int,
)

/** The tag as written, and the project the container belonged to before, if it was tagged already. */
data class UpsertedContainerTag(val row: ContainerTagRow, val priorProjectId: Int?)

/**
 * Creates a tag, or moves the one already on that container to the new project, so re-tagging is
 * one row, not two.
 *
 * **Which tag is "already on that container" depends on the kind** (MCO-873). A position holds at
 * most one container that cannot move, and the unique index says so for everything but shulker
 * boxes. A box tag's position is only where the box was last seen, so two box tags can share one,
 * and so can a box and the chest it sits in. Re-tagging a box therefore finds the box tag that is
 * placed at the position, and never a chest's tag, a box that is being carried, or a `missing` box,
 * which is somewhere else and can turn up again. A chest broken and replaced by a box gets a second
 * tag, and the chest's goes at the reporter's next read.
 *
 * **Re-tagging the same kind keeps the reading; changing kind discards it.** Re-tagging is normally
 * the same physical container being pointed at a different project, so its last reading stays valid
 * and simply counts toward the new project — the next sweep re-filters it to that project's items.
 * But if the `kind` changed, the block itself changed: someone broke the chest and put a barrel
 * there. Keeping `state = 'ok'` then would present a reading of a container that no longer exists
 * as current, and the contents hang off this row id, so those stale contents would keep counting.
 * So the reporter's columns follow `kind`.
 *
 * **Re-tagging always clears the stamp.** A re-tag is a person pointing at the container standing
 * there now, which may be a new one: a chest broken and replaced before the sweep noticed. Kept, the
 * stamp would make the sweep find the new chest unstamped and delete the tag just made. The same
 * container is unharmed: it still carries a stamp with this tag's id, which matches.
 *
 * Two first tags of one position at once both find nothing and both insert. The insert skips on the
 * unique index rather than failing, and the loser updates the winner's row instead.
 *
 * Tagging cannot check that a container is standing at the position: the webapp cannot see the
 * world. A tag on an empty position is reported `gone` at the reporter's first read, and deleted.
 */
object UpsertContainerTagStep : Step<UpsertContainerTagInput, AppFailure.DatabaseError, UpsertedContainerTag> {
    override suspend fun process(input: UpsertContainerTagInput): Result<AppFailure.DatabaseError, UpsertedContainerTag> =
        DatabaseSteps.transaction<UpsertContainerTagInput, UpsertedContainerTag> { tx ->
            object : Step<UpsertContainerTagInput, AppFailure.DatabaseError, UpsertedContainerTag> {
                override suspend fun process(
                    inner: UpsertContainerTagInput,
                ): Result<AppFailure.DatabaseError, UpsertedContainerTag> {
                    var existing = findExisting(tx, inner).getOrElse { return Result.failure(it) }
                    if (existing == null) {
                        val inserted = insert(tx, inner).getOrElse { return Result.failure(it) }
                        if (inserted != null) {
                            val row = readBack(tx, inserted).getOrElse { return Result.failure(it) }
                                ?: return Result.failure(AppFailure.DatabaseError.NoIdReturned)
                            return Result.success(UpsertedContainerTag(row, null))
                        }
                        // Another request tagged this position between the look and the insert.
                        existing = findExisting(tx, inner).getOrElse { return Result.failure(it) }
                            ?: return Result.failure(AppFailure.DatabaseError.NoIdReturned)
                    }
                    update(tx, existing.first, inner).getOrElse { return Result.failure(it) }
                    val id = existing.first
                    val row = readBack(tx, id).getOrElse { return Result.failure(it) }
                        ?: return Result.failure(AppFailure.DatabaseError.NoIdReturned)
                    return Result.success(UpsertedContainerTag(row, existing?.second))
                }
            }
        }.process(input)

    /** The tag already on the container at this position, as (id, project_id). Locked for the update. */
    private suspend fun findExisting(tx: TransactionConnection, input: UpsertContainerTagInput) =
        DatabaseSteps.query<Unit, Pair<Long, Int>?>(
            sql = SafeSQL.select(
                """
                SELECT id, project_id
                FROM container_tags
                WHERE world_id = ? AND dimension = ? AND x = ? AND y = ? AND z = ?
                  AND CASE WHEN ? = 'shulker_box'
                           THEN kind = 'shulker_box' AND location_kind = 'placed' AND state <> 'missing'
                           ELSE kind <> 'shulker_box' END
                ORDER BY id
                LIMIT 1
                FOR UPDATE
                """.trimIndent()
            ),
            parameterSetter = { st, _ ->
                st.setInt(1, input.worldId)
                st.setString(2, input.dimension)
                st.setInt(3, input.x)
                st.setInt(4, input.y)
                st.setInt(5, input.z)
                st.setString(6, input.kind)
            },
            resultMapper = { if (it.next()) it.getLong("id") to it.getInt("project_id") else null },
            transactionConnection = tx,
        ).process(Unit)

    /** The new tag's id, or null when a concurrent request took the position first. */
    private suspend fun insert(tx: TransactionConnection, input: UpsertContainerTagInput) =
        DatabaseSteps.query<Unit, Long?>(
            sql = SafeSQL.insert(
                """
                INSERT INTO container_tags
                    (world_id, project_id, dimension, x, y, z, group_key, kind, tagged_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (world_id, dimension, x, y, z) WHERE kind <> 'shulker_box' DO NOTHING
                RETURNING id
                """.trimIndent()
            ),
            parameterSetter = { st, _ ->
                st.setInt(1, input.worldId)
                st.setInt(2, input.projectId)
                st.setString(3, input.dimension)
                st.setInt(4, input.x)
                st.setInt(5, input.y)
                st.setInt(6, input.z)
                st.setString(7, input.groupKey)
                st.setString(8, input.kind)
                st.setInt(9, input.taggedBy)
            },
            resultMapper = { if (it.next()) it.getLong("id") else null },
            transactionConnection = tx,
        ).process(Unit)

    private suspend fun update(tx: TransactionConnection, id: Long, input: UpsertContainerTagInput) =
        DatabaseSteps.update<Unit>(
            sql = SafeSQL.update(
                """
                UPDATE container_tags
                SET project_id   = ?,
                    group_key    = ?,
                    tagged_by    = ?,
                    tagged_at    = CURRENT_TIMESTAMP,
                    state        = CASE WHEN kind IS DISTINCT FROM ? THEN 'unreadable' ELSE state END,
                    last_seen_at = CASE WHEN kind IS DISTINCT FROM ? THEN NULL ELSE last_seen_at END,
                    stamped      = FALSE,
                    kind         = ?
                WHERE id = ?
                """.trimIndent()
            ),
            parameterSetter = { st, _ ->
                st.setInt(1, input.projectId)
                st.setString(2, input.groupKey)
                st.setInt(3, input.taggedBy)
                st.setString(4, input.kind)
                st.setString(5, input.kind)
                st.setString(6, input.kind)
                st.setLong(7, id)
            },
            transactionConnection = tx,
        ).process(Unit)

    private suspend fun readBack(tx: TransactionConnection, id: Long) =
        DatabaseSteps.query<Unit, ContainerTagRow?>(
            sql = SafeSQL.select(
                """
                SELECT $CONTAINER_TAG_COLUMNS
                FROM container_tags ct
                LEFT JOIN minecraft_profiles mp ON mp.user_id = ct.tagged_by
                WHERE ct.id = ?
                """.trimIndent()
            ),
            parameterSetter = { st, _ -> st.setLong(1, id) },
            resultMapper = { if (it.next()) it.mapToContainerTag() else null },
            transactionConnection = tx,
        ).process(Unit)
}

/**
 * Untags a container. Returns affected-row count (0 when the tag is absent or belongs to another
 * world).
 *
 * MCO-532's `container_contents` will hang off this row with `ON DELETE CASCADE`, so once that
 * table exists the chest's contribution to the measurement disappears with the tag and the reporter
 * never has to be told. That table does not exist yet; nothing cascades today.
 */
object DeleteContainerTagStep : Step<ContainerTagKey, AppFailure.DatabaseError, Int> {
    override suspend fun process(input: ContainerTagKey) =
        DatabaseSteps.update<ContainerTagKey>(
            sql = SafeSQL.delete("DELETE FROM container_tags WHERE world_id = ? AND id = ?"),
            parameterSetter = { st, key ->
                st.setInt(1, key.worldId)
                st.setLong(2, key.id)
            },
        ).process(input)
}
