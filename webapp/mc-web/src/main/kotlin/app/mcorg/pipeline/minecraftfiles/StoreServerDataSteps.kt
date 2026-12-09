package app.mcorg.pipeline.minecraft

import app.mcorg.config.CacheManager
import app.mcorg.domain.model.minecraft.*
import app.mcorg.domain.model.resources.ResourceQuantity
import app.mcorg.domain.model.resources.ResourceSource
import app.mcorg.pipeline.Result
import app.mcorg.pipeline.Step
import app.mcorg.pipeline.DatabaseSteps
import app.mcorg.pipeline.SafeSQL
import app.mcorg.pipeline.TransactionConnection
import app.mcorg.pipeline.failure.AppFailure
import org.slf4j.LoggerFactory
import java.sql.Types

data object StoreMinecraftDataStep : Step<ServerData, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: ServerData): Result<AppFailure.DatabaseError, Unit> {
        val logger = LoggerFactory.getLogger(this.javaClass)

        return DatabaseSteps.transaction { connection ->
            object : Step<ServerData, AppFailure.DatabaseError, Unit> {
                override suspend fun process(input: ServerData): Result<AppFailure.DatabaseError, Unit> {
                    StoreMinecraftVersionStep(connection).process(input.version)

                    StoreMinecraftItemDataStep(connection).process(StoredItems(input.version, input.items, input.itemFacts))

                    StoreResourceSourcesStep(connection).process(input.version to input.sources)

                    return Result.success()
                } }
        }.process(input)
            .peek {
                CacheManager.onVersionIngested(input.version.toString())
                logger.info("Successfully stored server data for version ${input.version}.")
            }
    }
}

private data class StoreMinecraftVersionStep(val connection: TransactionConnection) : Step<MinecraftVersion.Release, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: MinecraftVersion.Release): Result<AppFailure.DatabaseError, Unit> {
        val logger = LoggerFactory.getLogger(this.javaClass)
        // DO NOTHING is right here: `version` is the row's only column besides its surrogate id,
        // so a conflicting row carries no extraction output that could go stale (MCO-502 sweep).
        return DatabaseSteps.update<MinecraftVersion.Release>(
            sql = SafeSQL.insert("INSERT INTO minecraft_version (version) VALUES (?) ON CONFLICT (version) DO NOTHING"),
            parameterSetter = { statement, version ->
                statement.setString(1, version.toString())
            },
            connection
        ).process(input).map {
            logger.info("Stored minecraft version $input in the database.")
        }
    }
}

private data class StoredItems(
    val version: MinecraftVersion.Release,
    val itemsAndTags: List<MinecraftId>,
    val itemFacts: ItemFacts?,
)

private data class StoreMinecraftItemDataStep(val connection: TransactionConnection) : Step<StoredItems, AppFailure.DatabaseError, Unit> {
    override suspend fun process(input: StoredItems): Result<AppFailure.DatabaseError, Unit> {
        val logger = LoggerFactory.getLogger(javaClass)
        return try {
            val (version, itemsAndTags, itemFacts) = input

            val tags = itemsAndTags.filterIsInstance<MinecraftTag>().distinctBy { it.id }
            val tagItems = tags.flatMap { it.content }
            val allItems = (itemsAndTags.filterIsInstance<Item>() + tagItems).distinctBy { it.id }

            // Retire ids this version no longer has. The insert below is an upsert and can only
            // add or correct rows, so without this the catalog is append-only and *no* extraction
            // change that removes an item can ever take effect — a pruned id would sit in
            // minecraft_items forever, permanently BLOCKED (MCO-313).
            //
            // Deliberately surgical rather than delete-all-then-reinsert: the FKs from
            // minecraft_tag_item and resource_source_* are ON DELETE CASCADE, so a blanket delete
            // would churn every source row on every ingest. Only genuinely-absent ids are removed,
            // and those have no sources to cascade to by construction.
            //
            // Skipped entirely when extraction produced nothing: `item_id <> ALL ('{}')` is TRUE for
            // every row, so an empty list would delete the version's whole catalog — and cascade its
            // tags and sources with it — silently, inside this transaction. A version with no items
            // is always an extraction fault, never a real registry, so refuse rather than obey.
            if (allItems.isEmpty()) {
                logger.warn("Extraction produced no items for minecraft version $version; skipping retirement to avoid wiping the catalog.")
            } else {
                DatabaseSteps.update<List<Item>>(
                    sql = SafeSQL.delete("DELETE FROM minecraft_items WHERE version = ? AND item_id <> ALL (?)"),
                    parameterSetter = { statement, items ->
                        statement.setString(1, version.toString())
                        statement.setArray(2, statement.connection.createArrayOf("text", items.map { it.id }.toTypedArray()))
                    },
                    transactionConnection = connection
                ).process(allItems)
                    // Propagate rather than swallow: a failed retirement followed by a successful
                    // ON CONFLICT DO NOTHING insert would report a clean ingest while leaving the
                    // stale ids in place. Mirrors StoreResourceSourcesStep's delete.
                    .also { if (it is Result.Failure) return it }
                    .map { removed ->
                        if (removed > 0) {
                            logger.info("Retired $removed stale item(s) for minecraft version $version no longer in the registry.")
                        }
                    }
            }

            // DO UPDATE, not DO NOTHING, for the same reason as the tag insert below (MCO-502):
            // item_name is extraction output, so an extraction change that renames an item has to
            // be able to land. With DO NOTHING the name was write-once per version — the re-ingest
            // ran to completion, logged its row count, and changed nothing.
            //
            // The WHERE is what makes that safe at item scale, and it was measured there rather
            // than inferred from the tag table, which is 19x smaller (2,427 rows). Against the catalog
            // (45,821 items over 31 versions), re-storing identical names:
            //   guarded (this)     0 rows updated, 0 pages dirtied, 0 dead tuples, 7.2 MB WAL, 217 ms
            //   unguarded (no WHERE)  45,821 rows updated, 514 pages dirtied, 31.0 MB WAL, 822 ms
            //   old DO NOTHING     0 rows updated, 4.5 MB WAL, 171 ms
            // So the guard holds steady-state churn at exactly zero; the residual 2.7 MB over
            // DO NOTHING is the per-conflict row lock DO UPDATE takes before it can evaluate the
            // filter, and it buys the ability to ever correct a name. It is not a nightly cost
            // either: an unchanged version is skipped in GetServerFilesPipeline long before this
            // statement, so this only runs on the forced re-ingest a rename needs anyway.
            //
            // max_stack_size and is_item (MCO-706) are in both the SET and the guard. With only
            // item_name in the guard, the re-ingest that fills them would match every existing row,
            // find its name unchanged, and leave both columns empty.
            DatabaseSteps.batchUpdate<Item>(
                sql = SafeSQL.insert("""
                    INSERT INTO minecraft_items (version, item_id, item_name, max_stack_size, is_item)
                    VALUES (?, ?, ?, ?, ?)
                    ON CONFLICT (version, item_id) DO UPDATE SET
                        item_name = EXCLUDED.item_name,
                        max_stack_size = EXCLUDED.max_stack_size,
                        is_item = EXCLUDED.is_item
                    WHERE (minecraft_items.item_name, minecraft_items.max_stack_size, minecraft_items.is_item)
                        IS DISTINCT FROM (EXCLUDED.item_name, EXCLUDED.max_stack_size, EXCLUDED.is_item)
                """.trimIndent()),
                parameterSetter = { statement, item ->
                    statement.setString(1, version.toString())
                    statement.setString(2, item.id)
                    statement.setString(3, item.name)
                    val stackSize = itemFacts?.maxStackSizeOf(item.id)
                    if (stackSize == null) statement.setNull(4, Types.SMALLINT) else statement.setShort(4, stackSize.toShort())
                    val isItem = itemFacts?.isItem(item.id)
                    if (isItem == null) statement.setNull(5, Types.BOOLEAN) else statement.setBoolean(5, isItem)
                },
                transactionConnection = connection
            ).process(allItems).map {
                logger.info("Stored ${itemsAndTags.size} items for minecraft version $version in the database.")
            }

            // DO UPDATE, not DO NOTHING: a tag's name is extraction output like everything else,
            // and an extraction change that renames one has to be able to land. MCO-489 renamed
            // every tag ("Smelts To Glass" -> "Red Sand or Sand") and bumped ExtractionVersion to
            // trigger the re-ingest — which then wrote nothing, because the row already existed.
            //
            // The WHERE keeps it a genuine no-op when the name is unchanged, so the daily ingest
            // does not rewrite every row of every version for nothing.
            DatabaseSteps.batchUpdate<MinecraftTag>(
                sql = SafeSQL.insert("""
                    INSERT INTO minecraft_tag (version, tag, name)
                    VALUES (?, ?, ?)
                    ON CONFLICT (version, tag) DO UPDATE SET name = EXCLUDED.name
                    WHERE minecraft_tag.name IS DISTINCT FROM EXCLUDED.name
                """.trimIndent()),
                parameterSetter = { statement, tag ->
                    statement.setString(1, version.toString())
                    statement.setString(2, tag.id)
                    statement.setString(3, tag.name)
                },
                transactionConnection = connection
            ).process(tags).map {
                logger.info("Stored ${tags.size} tags for minecraft version $version in the database.")
            }

            // DO NOTHING is right here, and stays: minecraft_tag_item is a pure join row whose
            // only non-key column is `created_at`, a first-seen stamp that must not be rewritten.
            // The membership fact is entirely in the key, so a conflicting row is already correct
            // and there is nothing an upsert could carry (checked when MCO-502 swept this file).
            DatabaseSteps.batchUpdate<Pair<MinecraftTag, Item>>(
                sql = SafeSQL.insert("""
                    INSERT INTO minecraft_tag_item (version, tag, item)
                    VALUES (?, ?, ?)
                    ON CONFLICT (version, tag, item) DO NOTHING
                """.trimIndent()),
                parameterSetter = { statement, (tag, item) ->
                    statement.setString(1, version.toString())
                    statement.setString(2, tag.id)
                    statement.setString(3, item.id)
                },
                transactionConnection = connection
            ).process(tags.flatMap { tag -> tag.content.map { item -> tag to item } }).map {
                logger.info("Stored tag-item relationships for minecraft version $version in the database.")
            }
        } catch (e: Exception) {
            logger.error("Error while storing minecraft item data for version ${input.version}", e)
            Result.failure(AppFailure.DatabaseError.UnknownError)
        }
    }
}

private data class StoreResourceSourcesStep(val connection: TransactionConnection) : Step<Pair<MinecraftVersion.Release, List<ResourceSource>>, AppFailure, Unit> {
    override suspend fun process(input: Pair<MinecraftVersion.Release, List<ResourceSource>>): Result<AppFailure, Unit> {
        return try {
            val (version, sources) = input

            // resource_source has no natural unique key and its insert below is not idempotent, so a
            // re-ingest of an existing version would duplicate every source. Clear this version's
            // sources first (FK ON DELETE CASCADE removes the produced/consumed children); nothing
            // outside ingestion references these rows. Runs inside the enclosing transaction, so a
            // later failure rolls the delete back too. (MCO-168)
            DatabaseSteps.update<MinecraftVersion.Release>(
                sql = SafeSQL.delete("DELETE FROM resource_source WHERE version = ?"),
                parameterSetter = { statement, v -> statement.setString(1, v.toString()) },
                connection
            ).process(version).let { if (it is Result.Failure) return it }

            DatabaseSteps.batchUpdate<ResourceSource>(
                sql = SafeSQL.with("""
                    WITH inserted_source AS (
                        INSERT INTO resource_source (version, source_type, created_from_filename)
                        VALUES (?, ?, ?)
                        RETURNING id, version
                    ),
                    produced_items AS (
                        INSERT INTO resource_source_produced_item (version, resource_source_id, item, count, expected_yield, yield_unknown)
                        SELECT inserted_source.version, inserted_source.id,
                               unnest(?::text[]), unnest(?::int[]), unnest(?::float8[]), unnest(?::boolean[])
                        FROM inserted_source
                        WHERE array_length(?::text[], 1) > 0
                        RETURNING id
                    ),
                    produced_tags AS (
                        INSERT INTO resource_source_produced_tag (version, resource_source_id, tag, count, expected_yield, yield_unknown)
                        SELECT inserted_source.version, inserted_source.id,
                               unnest(?::text[]), unnest(?::int[]), unnest(?::float8[]), unnest(?::boolean[])
                        FROM inserted_source
                        WHERE array_length(?::text[], 1) > 0
                        RETURNING id
                    ),
                    consumed_items AS (
                        INSERT INTO resource_source_consumed_item (version, resource_source_id, item, count)
                        SELECT inserted_source.version, inserted_source.id,
                               unnest(?::text[]), unnest(?::int[])
                        FROM inserted_source
                        WHERE array_length(?::text[], 1) > 0
                        RETURNING id
                    ),
                    consumed_tags AS (
                        INSERT INTO resource_source_consumed_tag (version, resource_source_id, tag, count)
                        SELECT inserted_source.version, inserted_source.id,
                               unnest(?::text[]), unnest(?::int[])
                        FROM inserted_source
                        WHERE array_length(?::text[], 1) > 0
                        RETURNING id
                    )
                    SELECT id FROM inserted_source
                """.trimIndent()),
                parameterSetter = { statement, source ->
                    val producedItems = source.producedItems.filter { it.first is Item }
                    val producedTags = source.producedItems.filter { it.first is MinecraftTag }
                    val consumedItems = source.requiredItems.filter { it.first is Item }
                    val consumedTags = source.requiredItems.filter { it.first is MinecraftTag }

                    fun yieldsOf(pairs: List<Pair<MinecraftId, ResourceQuantity>>): Array<Double?> =
                        pairs.map { (it.second as? ResourceQuantity.ExpectedYield)?.expected }.toTypedArray()

                    // Only a loot drop with no readable rate is Unknown; a recipe's or trade's count is
                    // not, and RuntimeCalculation (a trade priced at runtime) is left out on purpose.
                    fun unknownsOf(pairs: List<Pair<MinecraftId, ResourceQuantity>>): Array<Boolean> =
                        pairs.map { it.second == ResourceQuantity.Unknown }.toTypedArray()

                    // Insert source (3 parameters)
                    statement.setString(1, version.toString())
                    statement.setString(2, source.type.id)
                    statement.setString(3, source.filename)

                    // Produced items (5 parameters: items, counts, expected yields, unknown flags, check array)
                    statement.setArray(4, connection.connection.createArrayOf("text", producedItems.map { it.first.id }.toTypedArray()))
                    statement.setArray(5, connection.connection.createArrayOf("integer", producedItems.map { it.second.toDatabaseCount() }.toTypedArray()))
                    statement.setArray(6, connection.connection.createArrayOf("float8", yieldsOf(producedItems)))
                    statement.setArray(7, connection.connection.createArrayOf("boolean", unknownsOf(producedItems)))
                    statement.setArray(8, connection.connection.createArrayOf("text", producedItems.map { it.first.id }.toTypedArray()))

                    // Produced tags (5 parameters)
                    statement.setArray(9, connection.connection.createArrayOf("text", producedTags.map { it.first.id }.toTypedArray()))
                    statement.setArray(10, connection.connection.createArrayOf("integer", producedTags.map { it.second.toDatabaseCount() }.toTypedArray()))
                    statement.setArray(11, connection.connection.createArrayOf("float8", yieldsOf(producedTags)))
                    statement.setArray(12, connection.connection.createArrayOf("boolean", unknownsOf(producedTags)))
                    statement.setArray(13, connection.connection.createArrayOf("text", producedTags.map { it.first.id }.toTypedArray()))

                    // Consumed items (3 parameters)
                    statement.setArray(14, connection.connection.createArrayOf("text", consumedItems.map { it.first.id }.toTypedArray()))
                    statement.setArray(15, connection.connection.createArrayOf("integer", consumedItems.map { it.second.toDatabaseCount() }.toTypedArray()))
                    statement.setArray(16, connection.connection.createArrayOf("text", consumedItems.map { it.first.id }.toTypedArray()))

                    // Consumed tags (3 parameters)
                    statement.setArray(17, connection.connection.createArrayOf("text", consumedTags.map { it.first.id }.toTypedArray()))
                    statement.setArray(18, connection.connection.createArrayOf("integer", consumedTags.map { it.second.toDatabaseCount() }.toTypedArray()))
                    statement.setArray(19, connection.connection.createArrayOf("text", consumedTags.map { it.first.id }.toTypedArray()))
                },
                transactionConnection = connection
            ).process(sources).map {
                val logger = LoggerFactory.getLogger(javaClass)
                logger.info("Stored ${sources.size} resource sources for minecraft version $version in the database.")
            }
        } catch (e: Exception) {
            val logger = LoggerFactory.getLogger(javaClass)
            logger.error("Error while storing resource sources for version ${input.first}", e)
            Result.failure(AppFailure.DatabaseError.UnknownError)
        }
    }

    private fun ResourceQuantity.toDatabaseCount(): Int {
        return when (this) {
            ResourceQuantity.Unknown,
            ResourceQuantity.RuntimeCalculation,
            is ResourceQuantity.ExpectedYield -> 1
            is ResourceQuantity.ItemQuantity -> this.itemQuantity
        }
    }
}
