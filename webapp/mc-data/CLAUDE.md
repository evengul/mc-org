# mc-data

Minecraft server data extraction — parses recipes, loot tables, items, and tags from Minecraft's generated JSON data files.

## Purpose

Takes extracted Minecraft server JAR data (JSON files) and produces structured `ServerData` containing all items, recipes, and resource sources. This feeds into `mc-engine`'s graph builder.

## Tech

- Depends on: `mc-domain`, `mc-pipeline` (uses Step/Result pattern)
- Uses SLF4J for logging
- Maven build, JVM 21 target
- Package: `app.mcorg.data.minecraft.*`

## Structure

```
ExtractServerDataSteps.kt   — Top-level orchestration: ExtractMinecraftDataStep, DeleteFileStep
PathResolvers.kt             — Resolves file paths within extracted server data (pre/post-1.21 naming)
extract/
  ExtractRelevantMinecraftFilesStep.kt — Extracts JSON files from server JAR (nested zip)
  ExtractionContext.kt        — Immutable per-version context (names, tags, item registry)
                                + ExtractionContextFactory + ResourceSource.withNames
  ExtractItemsStep.kt         — Maps the context's lang-derived item registry to Items
  RunDataGeneratorStep.kt     — Runs Mojang's data generator (--reports) on the server jar
  ItemFactsLoader.kt          — Item registry + stack sizes from the reports, or the fixed table
  ExtractResourceSources.kt   — Combines recipes + loot + trades into ResourceSources
  ExtractVillagerTradesStep.kt — Parses villager trade JSON (26.1+)
  ItemVariants.kt             — Which potion/enchanted-book variants a version has, and their names
  VariantModifiers.kt         — Which variant a stack becomes after its loot/trade modifiers
  BlockTransformers.kt        — Axe/hoe/shovel block transformers as in-world transforms (26.3+);
                                replaces SyntheticSources' strip/path/farmland from 26.3 (MCO-711)
  JsonResultUtils.kt          — JSON parsing helpers
  ParseFilesRecursively.kt    — Stateless concurrent recursive JSON-directory walker
  loot/
    ExtractLootTables.kt       — Loot table orchestration (type whitelist, hardcoded loot)
    LootTableParser.kt         — Parses tables, pools, and entries (mutually recursive, one class)
    LootConditions.kt          — Condition chances for the baseline player, and for one who made
                                 the drop's choices (tool, kind of mob); block-state rules
    LootTableReferences.kt     — Which referenced tables a parent dilutes (weight, rolls, chance)
    LootYield.kt               — LootEntry/LootDrop models, number providers, modifiers
  recipe/
    ExtractRecipesStep.kt      — Recipe extraction orchestration (type dispatch)
    ShapedRecipeParser.kt      — 3x3 crafting grid recipes
    ShapelessRecipeParser.kt   — Orderless crafting recipes
    SimpleRecipeParser.kt      — Smelting, smoking, blasting, etc.
    SmithingTransformParser.kt — Smithing table recipes
    TransmuteRecipeParser.kt   — Transmutation recipes
    CraftingImbueParser.kt     — crafting_imbue recipes (26.1+)
    BrewingRecipeParser.kt     — brewing recipes (26.3+): one potion variant into another
    CraftingValuesParser.kt    — Shared crafting value extraction
    ItemRefParser.kt           — parseItemRef: one helper for all ingredient/result id spellings
    RecipeItemIdParser.kt      — Result-item id resolution across version schemas
    RecipeQuantityParser.kt    — Quantity extraction
    MinecraftIdFactory.kt      — Creates MinecraftId from raw strings
failure/
  ExtractionFailure.kt        — Error types for extraction failures
```

## Key Concepts

- `ExtractMinecraftDataStep` builds an **`ExtractionContext`** once per version (display names
  from `lang/en_us.json`, item/block tags, and the item registry derived from lang keys), then
  passes it to the item/recipe/loot/trade steps as their Step input. There is no global or
  mutable state — parsers are pure functions of (context, json).
- Tag names collide between `tags/item/` and `tags/block/` (e.g. `banners`); the context loads
  item tags with precedence and block tags only fill unused names, deterministically.
- Names are resolved at the end of each step via the shared `ResourceSource.withNames(context)`.
- All extraction is **fail-fast by design**: any single bad file fails the whole version with
  `ExtractionFailure.Multiple` so new/changed formats are noticed, not silently dropped.
  Unknown recipe types that contain `_special_` are deliberately IGNORED instead, as are the
  types whose result is a *component* written onto an item whose id does not change — they
  flatten to `x -> x` (`smithing_trim`, `crafting_decorated_pot`, `crafting_dye`).
- **Brewing (26.3+, MCO-568).** `minecraft:brewing` writes a potion onto a bottle whose item id
  does not change, which used to put it on the ignored list. The potion is a variant with an id
  of its own (below), so `BrewingRecipeParser` reads it as one variant turning into another:
  3 bottles + 1 reagent -> 3 bottles, fuel not charged. A variant the version's catalog lacks
  fails the version (`checkBrewingVariants`). Before 26.3 brewing is game code and no version
  has it; every version with variants does get `synthetic/water_bottle.json`.
- **Item variants (MCO-444).** Potions, splash and lingering potions, tipped arrows and enchanted
  books are one registry item each in the game, told apart by a data component. Here every variant
  is an item of its own, `minecraft:<base>/<potion>` or `minecraft:enchanted_book/<id>/<level>`
  (`ItemVariant` in mc-domain is the only thing that parses them). `ItemVariantRegistry` decides
  which a version has, from its lang file and two fixed tables (`long_`/`strong_` forms, maximum
  levels); an unknown lang name fails the version, and ingestion checks the potions against the
  data generator's registry. `VariantModifiers` reads `set_potion`, `set_random_potion`,
  `enchant_randomly` and `set_enchantments` in loot and trades; a random roll spreads the yield
  over every variant. 26.3 renamed the trade key `given_item_modifiers` to `given_item_modifier`
  — the reader takes both.
- **Fail-fast only covers what the parsers read.** A key that *moves* is loud; a key that is
  merely no longer read is silent, and the suite stays green while the numbers go wrong. 26.3
  renamed the loot `functions` holder to `modifier` and its discriminator to `type`, which
  would have flattened 557 `set_count` yields to the 1.0 default without failing anything —
  so when a version bumps, diff the raw JSON rather than trusting a green run (MCO-567). The
  yield shape per version is worth a look: `expected_yield = 1.0` counts suddenly dominating
  a version is the signature.
- Output is `ServerData` containing items + resource sources + `ItemFacts`.
- **Item facts come from Mojang's data generator, not the jar's `data/` folder** (MCO-706).
  Ingestion runs `net.minecraft.data.Main --reports` on the server jar (`RunDataGeneratorStep`,
  a second JVM capped at `-Xmx512m`), writing into the extraction directory. `registries.json`
  says which catalog ids are items (every version); the stack size is in `items.json` (1.20.5–1.21.x,
  `components` a list in 1.20.5–1.20.6 and an object from 1.21), in one file per item under
  `minecraft/components/item/` (26.x), or in the committed table
  `src/main/resources/stack-sizes/1.18-1.20.4.tsv` (before 1.20.5, which wrote no components;
  its header says how it was built and checked, `tools/build_stack_size_table.py` rebuilds it).
  The version picks the layout, and a registry item without a stack size fails the version.
  The E2E tests' cached extractions have no reports, which is why `ExtractionContextFactory`
  does not load them and `ExtractMinecraftDataStep` does.
- Temporary files are cleaned up via `DeleteFileStep` in a `finally` block.
- **Changing extraction output for the same server jar** (new/changed synthetic sources, recipe/loot
  parsers, item/tag mapping) must bump `ExtractionVersion.CURRENT` and add a matching `History:` line in
  `ExtractionVersion.kt`. Ingestion re-ingests any version whose stored `extraction_version` is older than
  `CURRENT`, so the bump triggers exactly one automatic re-ingest per version — without it, unchanged jars
  keep their stale data.

## Build

```bash
cd webapp && mvn compile -pl mc-data
mvn test -pl mc-data
```

## Tests

Two categories of tests:

**Unit tests** (always run, no external data needed):
- Parser tests use inline JSON strings via `Json.parseToJsonElement(...)`
- Cover all recipe parsers, loot table/pool/entry parsing, the extraction context,
  JSON utils, path resolvers, and MinecraftIdFactory
- `TestUtils.kt` provides `executeAndAssertSuccess`, `executeAndAssertFailure`, `assertResultSuccess`, `assertResultFailure`

**E2E tests** (require extracted Minecraft server data):
- `ExtractItemsStepTest`, `ExtractRecipesStepTest`, `ExtractLootTablesTest`, `ExtractVillagerTradesStepTest`
- Run against real server data across 30 Minecraft versions; steps take a context built via
  `ServerFileTest.contextFor(version)`
- `ServerFileTest` base class with `@BeforeAll` auto-downloads and extracts server JARs if data is missing
- `ServerFileDownloader` test utility fetches versions from Fabric MC API and server JARs from a GitHub Gist
- Downloaded data is cached in CI via GitHub Actions cache
- Data stored at `src/test/resources/servers/extracted/` (gitignored)
