# `minecraft:block_transformer` — extraction analysis

Status: **shipped for 26.3 (MCO-711, 2026-12).** §1–§5 are the snapshot-era analysis and
are kept as history. **Where they disagree with [§6](#6-the-263-release-what-is-actually-true-2026-12),
§6 wins**: the data is a plain datapack folder in the jar, not a generator report; its JSON
shape changed; and farmland and paths are read, not skipped.

> **Update 2026-08-11.** Re-checked against 26.3 snapshot 7 while shipping the hardcoded
> synthetic sources. The decision to wait still stands: **26.3 has not released** (planned
> "Q3 2026"), and **honeycomb/waxing is still hardcoded**, so the no-cycle finding in §3
> holds. The component gained an `update_from_neighbors` field; carriers are still only
> axes, hoes and shovels.
>
> Two corrections from measuring against the real ingested graph rather than the component
> JSON — see [§5](#5-what-changed-once-we-measured-the-graph-2026-08).

Origin: 26.3 Snapshot 2 (2026-06-30) added the `minecraft:block_transformer` data
component. It looked directly relevant to the synthetic in-world-transform sources we
just shipped ([synthetic-sources-design.md](synthetic-sources-design.md)), so we
investigated whether — and how — it can feed the graph.

## TL;DR

- `block_transformer` **is** the data-driven form of our `IN_WORLD_TRANSFORM`
  (`mcorg:in_world_transform`) MechanicType: item-on-block interaction turns one block
  into another, optionally dropping loot.
- ~~It is **not present in any datapack JSON inside the server JAR**~~ — true of snapshot 2
  only. **In the 26.3 release it is a datapack registry**, `data/minecraft/block_transformer/`
  in the jar, and an item names its transformer by id. See §6.
- The high-value payload is **log/wood stripping** (`oak_log → stripped_oak_log`, ×25 in the
  component — but only **×12 are actually gaps in our graph**, see §5.1), which today
  resolves *incorrectly* (circular self-break). It plugs into the existing
  `isConstructive()` / self-block-penalty machinery with **zero scorer change**.
- ~~Cost is an **ingestion-architecture change**~~ — superseded twice: the 26.3 data is plain
  JSON the existing unzip already reaches (one prefix added), and the ingest machine runs
  the data generator anyway since MCO-706 (≈2 s of generation per jar, not ~1 min).

---

## 1. What we were looking for

The question was narrow and decisive: **is `block_transformer` reachable by our
extraction pipeline, and if so in what shape?** Concretely:

- Does the component appear in files we already pull out of the server JAR
  (`data/minecraft/**` — recipes, loot tables, tags), or only somewhere we don't read?
- If we can get it, is the input-block → output-block mapping parseable into
  `ResourceSource` rows (requiredItems / producedItems), the way recipes and loot are?
- Which items/blocks does it cover, and how much of it is genuinely useful for planning
  vs. noise?

That determines whether this is "a new parser on the existing extraction" or "a new
capability in the ingestion pipeline."

## 2. How we went about finding it

Server JAR analysed: `26.3-snapshot-2`
(`https://piston-data.mojang.com/v1/objects/a6e2ae24c95dc838456927661a82434d26936d2f/server.jar`).

1. **Downloaded and unzipped the JAR.** Modern server JARs are a *bootstrap*: the real
   server lives at `META-INF/versions/26.3-snapshot-2/server-26.3-snapshot-2.jar`
   (found via `META-INF/versions.list`). Extracted that bundled jar.
2. **Grepped every `data/**.json` in the bundled jar for `block_transformer`.**
   Zero hits. Grepped the raw bytecode: **exactly one hit** — the component-id string
   constant in a class file. Conclusion: it is a *code-defined default component*, not a
   datapack resource. Also confirmed the jar ships **no** `reports/` or `items.json`.
3. **Ran the data generator** to see whether the component surfaces in generated reports:
   `java -DbundlerMainClass=net.minecraft.data.Main -jar server.jar --reports`.
   - First attempt failed: `UnsupportedClassVersionError` — class file version **69.0**,
     i.e. the jar requires **JDK 25**. (Local default was 21.) Pulled a Temurin 25 build
     and re-ran.
   - Output landed under `generated/reports/minecraft/components/item/<item>.json` — one
     file per item, each a `{ "components": { … } }` object. (Note: the old single
     `reports/items.json` is gone; components are now split per item.)
4. **Parsed the reports** for every item carrying the component and extracted the
   input→output pairs, `loot`, `sound`, and `consume_on_use` fields to gauge shape and
   value.

## 3. What we found

### Carriers

**21 items, all tools** — axes, hoes, shovels across all six material tiers
(`wooden`/`stone`/`copper`/`iron`/`golden`/`diamond`/`netherite`). **Honeycomb does
*not* carry it yet** — copper *waxing* (`wax_on`) is still handled by legacy interaction
code, not migrated to the component. (This matters for cycles — see below.)

### JSON shape (parseable)

Each component is a **list of rule objects**. The mapping we need is:

- **input block** = `block_state_provider.rules[].if_true.blocks` (a block id or list,
  predicate type `minecraft:matching_blocks`)
- **output block** = the `then` provider's `…state.Name`

Real example (`iron_axe`, first rule):

```json
{
  "block_state_provider": {
    "type": "minecraft:rule_based_state_provider",
    "rules": [{
      "if_true": { "type": "minecraft:matching_blocks", "blocks": "minecraft:oak_log" },
      "then": {
        "type": "minecraft:copy_properties_provider",
        "source_block_state_provider": {
          "type": "minecraft:simple_state_provider",
          "state": { "Name": "minecraft:stripped_oak_log", "Properties": { "axis": "y" } }
        }
      }
    }]
  },
  "item_damage_per_use": 1,
  "sound": "minecraft:item.axe.strip"
}
```

Other relevant fields on an entry: `loot` (a loot table id — extra drops on success),
`consume_on_use` (bool), `drop_strategy`, `transform_type` (`single_block` /
`copper_chest`), `particle`, `disallowed_faces`.

### What each tool does (verified extraction)

| Tool  | Rules | Breakdown |
|-------|------:|-----------|
| Axe   | 130 (identical across all tiers) | 25× **strip** (`item.axe.strip`: `oak_log→stripped_oak_log`, `oak_wood→stripped_oak_wood`, …), 45× **scrape** (`item.axe.scrape`: de-oxidise copper one step), 60× **wax_off** (`item.axe.wax_off`: `waxed_x → x`) |
| Hoe   | 3   | `coarse_dirt→dirt`, `rooted_dirt→dirt` (**+ `loot: minecraft:till/rooted_dirt`** → hanging_roots), and `→farmland` (no clean single input — uses a non-`matching_blocks` predicate) |
| Shovel| 1   | `→dirt_path` (no clean single input) |

`consume_on_use` reads as default (true) on every entry, but all 21 carriers are
**non-stackable tools**, so nothing is consumed — the spec note says `consume_on_use`
"only applies to stackable items." The tool is not a material; only the input block is.
So every source here has **one input block → one output block**, no consumed item.

### Value, in tiers

1. **Log/wood stripping (25 pairs) — the gold.** `stripped_*_log`/`stripped_*_wood` are
   extremely common build blocks and today resolve *wrong*: their only source in our
   graph is self-break loot (drops itself → circular). A `stripped_oak_log ← oak_log`
   `IN_WORLD_TRANSFORM` source makes the plan chain correctly to logging.
2. **Hoe tilling with loot (`rooted_dirt→dirt` + hanging_roots) — minor but free** once
   the parser exists.
3. **Copper scrape / wax_off (105 of 130 axe rules) — noise, recommend excluding.**
   Marginal planning value (weathered/waxed copper is time-gated in reality; scrape is a
   half-circular path), high node count, and it introduces reverse-weathering edges the
   graph doesn't otherwise model. Defer or gate behind a flag.

### Two convenient facts

- **The reception machinery already exists.** `block_transformer` *is*
  `IN_WORLD_TRANSFORM`. `SourceType.isConstructive()` already includes it, and the
  self-block-loot penalty was just broadened from "has a recipe sibling" to "has a
  constructive sibling" (synthetic-sources PR #334). So a stripped log's circular
  self-break is penalised **automatically** the moment the transform source exists —
  **no scorer change required.** `GatheringPlan` already maps `IN_WORLD_TRANSFORM →
  ActivityGroup.CRAFT`.
- **No cycle risk right now.** Because *waxing* (`wax_on`) is not yet on the component,
  `wax_off` has no data-driven inverse — so no `copper ↔ waxed_copper` 2-cycle. This can
  change if honeycomb gains the component in a later snapshot; revisit then (the graph's
  structural cycle rejection should cover it, but add a test).

## 4. What this means for the ingestion algorithm, post-26.3

Today `GetServerFilesPipeline` downloads a server JAR and extracts JSON straight out of
it (`data/minecraft/**`). `block_transformer` is **not** in that JSON, so consuming it
requires a genuinely new step:

1. **Run the data generator** on the downloaded JAR:
   `java -DbundlerMainClass=net.minecraft.data.Main -jar server.jar --reports`, then read
   `generated/reports/minecraft/components/item/*.json`. This is new capability, not a
   new parser — the ingest machine must now *execute* the JAR, not just unzip it.
   - **JDK version lock:** the generator refuses to run on an older JDK than the JAR was
     built with (26.3-snapshot-2 = class file 69.0 = JDK 25). The ingest environment's
     JDK must be ≥ the target version's. As Minecraft advances this is a moving
     requirement — worth pinning the ingest image to the newest JDK, or selecting a JDK
     per target version.
   - Runtime cost ~1 min per JAR to generate reports; acceptable for the daily
     ledger-driven ingest (only new/changed versions run).
   - **Version gating is free:** pre-26.3 JARs simply emit no `block_transformer` in
     their reports, so the extractor yields nothing for them. No special-casing.
2. **Parse the component reports into `ResourceSource`s** (a new `mc-data` extractor,
   mirroring `SyntheticSources` / the recipe parsers):
   - For each entry, read `if_true.blocks` (input) and `then…state.Name` (output).
     Emit a source: `producedItems = [output ×1]`, `requiredItems = [input ×1]`,
     `type = IN_WORLD_TRANSFORM`. If `loot` is present, resolve that loot table and add
     its averaged drops to `producedItems` (reuse `LootYield`).
   - **Dedupe across tool tiers** — the same (input, output) pair appears on every axe
     material. Emit one source per pair, keyed on the pair, not per tool. Filename
     convention e.g. `block_transform/<output>.json` (parallels `synthetic/<name>.json`).
   - **Skip entries with no `matching_blocks` input** (farmland, dirt_path) — no clean
     single input, and low planning value. Optionally hardcode those few as synthetic if
     ever wanted.
   - **Scope decision:** ship **strip (+ hoe-loot)** first; exclude copper scrape/wax_off
     unless we later decide the weathered-copper chains are worth the noise.
3. **Bump `ExtractionVersion.CURRENT`** (+ a `History:` line) so existing versions
   re-ingest once and pick up the new sources.

Everything downstream is already in place: graph builder treats these like any
`ResourceSource`; `IN_WORLD_TRANSFORM` already scores, groups, and triggers the
self-block penalty.

### Why wait for the full release

This is a snapshot. The component is brand-new and clearly mid-migration (only tools
carry it; waxing isn't on it yet; the farmland/dirt_path rules use predicates we don't
parse). It will very likely gain carriers and rules across the remaining snapshots
(honeycomb waxing, possibly more block interactions) before the autumn release. Building
the extractor now would target a moving format. Capture the approach (this doc), and
implement against the stable release — at which point the ingest-runs-the-generator step
is the one real piece of new architecture, and the strip payload is low-hanging fruit
that drops straight into the existing `IN_WORLD_TRANSFORM` machinery.

## 5. What changed once we measured the graph (2026-08)

The §3 analysis read the *component JSON*. Running the `circular` score diagnostic against
the real ingested graph (26.2.0) changed two conclusions.

### 5.1 Stripping is 12 pairs for us, not 25

The component carries 25 strip rules, but only **12** are circular in our graph:

```
stripped_{oak,birch,spruce,jungle,acacia,dark_oak,mangrove,cherry,pale_oak}_log
stripped_{crimson,warped}_stem
stripped_bamboo_block
```

The six-sided `stripped_*_wood` / `*_hyphae` variants are **craftable from their stripped
log**, so the recipe extractor already covers them and they were never broken. An extractor
that emits all 25 is not wrong, just redundant for half of them — worth deduping against
existing recipe sources rather than assuming every rule is a gap.

### 5.2 These entries are permanent, not scaffolding

The original framing implied the extractor would *replace* the hardcoded sources. It cannot:
**`block_transformer` only exists in 26.3+, and we support back to 1.18** (possibly 1.12
later). Everything below 26.3 stays on `SyntheticSources` forever.

So the extractor's job is **per-version supersession, not replacement** — for 26.3+ emit from
the generator reports and suppress the hardcoded equivalents; for older versions keep the
hardcoded ones. `SyntheticSources.all(itemIds)` is now filtered against the version's item
registry, which gives the natural seam: entries are written for the newest version and prune
themselves backwards.

### 5.3 Shipped ahead of this work

The hardcoded pass (ExtractionVersion 3) covered the 12 strips, `mud`, `dirt_path`,
`farmland`, and the filled bucket *items* (`water_bucket`/`lava_bucket`/`powder_snow_bucket`
— the latter two had no source at all). Copper scrape/wax_off remains excluded, but the
1.21.9 copper expansion made that a bigger call than §3 assumed — tracked as MCO-314.

## Open decisions for implementation time

*All four were settled by MCO-711; see §6.4.* Kept for the record:

1. **Scope:** strip + hoe-loot only, or also copper scrape/wax_off? (Recommend the
   former — but see MCO-314; the copper family is now ~24 circular ids, not a handful.)
2. **JDK selection** for the ingest generator step — pin newest, or per-version.
3. **Cycle test** if a later snapshot puts waxing on the component. (Still not on it as of
   26.3 snapshot 7.)
4. **Supersession rule** (§5.2): how a 26.3+ generated source suppresses its hardcoded twin
   without double-producing. Keying on (input, output) pair rather than filename is the
   obvious approach, since the filenames deliberately differ (`synthetic/` vs
   `block_transform/`).

## 6. The 26.3 release: what is actually true (2026-12)

Checked against the 26.2, 26.3 and 26.4-rc-1 server jars from Mojang's manifest (2026-12-03
and -04). Implemented in `mc-data/.../extract/BlockTransformers.kt` (MCO-711).

### 6.1 Where the data lives

`data/minecraft/block_transformer/<id>.json` in the bundled server jar — a datapack registry,
read by the same unzip as recipes and loot. An item's component only names it
(`"minecraft:block_transformer": "minecraft:axe"`); 21 items carry one, every axe, hoe and
shovel tier. No generator run is needed.

| Version    | Files |
|------------|-------|
| 26.2       | none — no `block_transformer/` folder |
| 26.3       | `axe.json`, `hoe.json`, `shovel.json` |
| 26.4-rc-1  | the same three, plus `honeycomb.json` (waxing), which **no item carries** — "currently only from dispensers" |

### 6.2 JSON shape

A file is a list of entries. Each entry's `block_state_provider` is `minecraft:rule_based`
(was `rule_based_state_provider`), a first-match list of `{if_true, then}`:

```json
{
  "if_true": { "type": "minecraft:matching_blocks", "blocks": "minecraft:oak_log" },
  "then": { "type": "minecraft:copy_properties", "source": { "id": "minecraft:stripped_oak_log", "properties": { "axis": "y" } } }
}
```

- `then` is `copy_properties` with `source.id` (axe), or a bare block state `{id, properties}`
  (hoe, shovel). The snapshot's nested `source_block_state_provider.state.Name` is gone.
- `if_true` is `matching_blocks`, `matching_block_tag`, or `all_of` over those. **Farmland
  and paths are not unreadable** (§3 said "no clean single input"): they are
  `all_of(matching_block_tag <tag>, matching_block_tag minecraft:air @ offset [0,1,0])`. The
  un-offset predicate is the input — `#turns_into_farmland` (grass block, dirt path, dirt) and
  `#turns_into_dirt_path` (grass block, dirt, podzol, coarse dirt, mycelium, rooted dirt); the
  offset one is "air above", a condition.
- Entry fields: `loot`, `consume_on_use` (26.4), `disallowed_faces`, `drop_strategy`,
  `transform_type`, `update_from_neighbors`, `particle`, `sound`, `item_damage_per_use`.

`axe.json` has seven entries: 25 strips, then scrape (`particle: scrape`, 39 + 3 + 3 rules)
and wax-off (`particle: wax_off`, 52 + 4 + 4). `hoe.json`: farmland and coarse dirt → dirt in
one entry; rooted dirt → dirt with `loot: minecraft:till/rooted_dirt` (hanging roots) in the
other.

### 6.3 What the extractor emits on 26.3

36 `IN_WORLD_TRANSFORM` sources, filename `block_transformer/<tool>/<input block>.json`: 25
strips (including the `*_wood`/`*_hyphae` and poplar that the hardcoded list lacked), 3
farmland, coarse dirt → dirt, rooted dirt → dirt + hanging roots, and 6 paths. A tag input
expands to one source per member. `SyntheticSources` drops its 12 strips, `dirt_path` and
`farmland` from 26.3; 26.2 and earlier keep them unchanged.

Measured with `cost-diagnostics prices` on 26.3.0, before and after: 29 of 1,534 items
change, 27 by source and 15 by price.

- 11 `stripped_*_wood`/`*_hyphae` get cheaper: wood is stripped directly (0.18 min) instead of
  crafted from stripped logs (0.22).
- 4 poplar items get dearer. Poplar was never in the hardcoded list, so `stripped_poplar_log`
  was priced by breaking itself (0.05, the circular answer). It is now stripped (0.15), and
  stripped poplar wood, the hanging sign and the shelf follow it.
- 12 strips, `dirt_path` and `farmland` keep their price and change only the source's file.
  `dirt_path` now names coarse dirt as its input: the six path inputs all cost 0.05, so the pick
  is a tie-break, not a judgement that coarse dirt is the better block.

`renewability-diagnostics` on 26.3.0 matches its snapshot.

### 6.4 The decisions

1. **Scope** — strip, till and path. Scrape and wax-off are skipped by `particle`, and left
   to MCO-314: scraping alone does not make `oxidized_copper` obtainable, it only adds edges
   away from it.
2. **Which transformers** — the three an item carries, hardcoded (`CARRIERS`). `honeycomb.json`
   is never read, so 26.4 gains no waxing and no `copper ↔ waxed_copper` cycle. A test pins it.
3. **JDK** — moot; no generator run.
4. **Supersession** — by version, not by (input, output) key: from 26.3 the data is complete
   for the three tools, so `SyntheticSources.all(itemIds, version)` drops the whole family.
5. **Loot** — `till/rooted_dirt.json` is folded into the rooted-dirt transform and no longer
   stored on its own. Alone it read as "hanging roots, for nothing".
6. **Rules with no input** (only a neighbour test) are skipped and logged; there are none in
   26.3. An unknown provider, predicate or `then` type fails the version, as every other parser
   in mc-data does.
