#!/usr/bin/env python3
"""Refresh the structure-density snapshot the cost model prices structure loot with.

Two facts, both *derived* from a Minecraft server jar rather than curated:

  1. **Density** -- each `worldgen/structure_set` carries its placement, and a
     `random_spread` structure occurs once per `spacing x spacing` chunk region, times
     `frequency` where present. So chunks searched per occurrence = spacing^2 / frequency.
  2. **Membership** -- each `structure/*.nbt` template names the blocks it places, and the
     template's top directory is the structure family. That is what separates an ender
     chest (End city only) from a campfire (villages) from a soul campfire (nowhere).

The curated half stays in the engine: one access multiplier per structure *class*
(overworld surface, overworld deep, ocean, nether, end). Density is how rare a structure
is; access is how hard it is to reach, and only the first is in Mojang's data.

## Why a committed snapshot rather than an ingestion step

Placements have not moved across 1.20 -> 26.2 (20 sets, 0 changed placements, identical
membership per set), so there is nothing for a per-version extraction step to track. And
the data does not exist before 1.20 -- 1.18 and 1.19 ship zero structure sets, because
worldgen was not JSON in the jar yet -- so a step would yield nothing for two of the
versions Seam ingests and would need this fallback regardless.

Mirrors `dump-item-ids.sh`: a committed snapshot, a script to refresh it, and a test that
fails when the newest version disagrees with what is committed.

Usage:
    scripts/dump-structure-density.py            # newest release from Mojang
    scripts/dump-structure-density.py 1.21.4     # a specific version
    scripts/dump-structure-density.py 26.4 --jar=/path/server.jar   # a jar already on disk
    scripts/dump-structure-density.py --natural-only   # refresh natural-blocks.txt alone
"""
import gzip
import io
import json
import os
import re
import sys
import urllib.request
import zipfile
from collections import defaultdict

MANIFEST = "https://launchermeta.mojang.com/mc/game/version_manifest_v2.json"

def _resource(name):
    return os.path.join(
        os.path.dirname(os.path.abspath(__file__)),
        "..", "mc-engine", "src", "main", "resources", "minecraft", name,
    )


DEST = _resource("structure-density.txt")

# Second snapshot, same jar, same run (MCO-527). The script's name is narrower than what it
# now does; it keeps it because one download and one drift check serve both, and splitting
# would mean fetching 60 MB twice to answer two questions about the same file.
NATURAL_DEST = _resource("natural-blocks.txt")

# A template directory is not always spelled like the structure_set that places it. Three
# of these are a judgement rather than a plural: a bastion and a fortress share the
# `nether_complexes` set, `underwater_ruin` templates are placed by `ocean_ruins`, and
# overworld `fossil` templates belong to no structure set at all (fossils are a worldgen
# feature, not a structure) so they are dropped rather than guessed at.
FAMILY_TO_SET = {
    "ancient_city": "ancient_cities",
    "bastion": "nether_complexes",
    "end_city": "end_cities",
    "igloo": "igloos",
    "nether_fossils": "nether_fossils",
    "pillager_outpost": "pillager_outposts",
    "ruined_portal": "ruined_portals",
    "shipwreck": "shipwrecks",
    "trail_ruins": "trail_ruins",
    "trial_chambers": "trial_chambers",
    "underwater_ruin": "ocean_ruins",
    "village": "villages",
    "woodland_mansion": "woodland_mansions",
}


def newest_release():
    manifest = json.load(urllib.request.urlopen(MANIFEST))
    return manifest["latest"]["release"], manifest


def server_jar(version, manifest):
    url = next(v["url"] for v in manifest["versions"] if v["id"] == version)
    meta = json.load(urllib.request.urlopen(url))
    sys.stderr.write(f"downloading server jar for {version} ...\n")
    return urllib.request.urlopen(meta["downloads"]["server"]["url"]).read()


def readers(jar_bytes):
    """The jar, plus the nested META-INF/versions jar where the data actually lives."""
    outer = zipfile.ZipFile(io.BytesIO(jar_bytes))
    nested = [n for n in outer.namelist()
              if re.match(r"META-INF/versions/.*/server-.*\.jar$", n)]
    out = []
    if nested:
        out.append(zipfile.ZipFile(io.BytesIO(outer.read(nested[0]))))
    out.append(outer)
    return out


# The worldgen folders the natural-block walk reads. `configured_feature/` was renamed
# `feature/` at 26.3, which also moved block-state providers and surface rules out of the
# features and noise settings into folders of their own, referenced by id. Every spelling is
# accepted, so one script reads 1.20 through today.
WORLDGEN_DIRS = (
    "biome", "noise_settings", "placed_feature", "configured_feature", "feature",
    "block_state_provider", "material_rule", "material_condition",
)


def read_jar(jar_bytes):
    """-> ({set_name: placement json}, {template_path: raw nbt}, {worldgen path: json}, {block ids})

    `structures/` was singularised to `structure/` at 1.21, the same rename that already
    forced fallbacks in ExtractRelevantMinecraftFilesStep, so both spellings are accepted.
    `loot_tables/` lost its plural at the same release; the block ids are read from either.
    """
    sets, templates, worldgen, blocks = {}, {}, {}, set()
    worldgen_path = re.compile(
        r"data/minecraft/worldgen/(" + "|".join(WORLDGEN_DIRS) + r")/(.+)\.json$"
    )
    for z in readers(jar_bytes):
        for name in z.namelist():
            m = re.match(r"data/minecraft/worldgen/structure_set/(.+)\.json$", name)
            if m and m.group(1) not in sets:
                sets[m.group(1)] = json.loads(z.read(name))
            m = re.match(r"data/minecraft/structures?/(.+)\.nbt$", name)
            if m and m.group(1) not in templates:
                templates[m.group(1)] = z.read(name)
            m = worldgen_path.match(name)
            if m and name not in worldgen:
                worldgen[name] = json.loads(z.read(name))
            m = re.match(r"data/minecraft/loot_tables?/blocks/(.+)\.json$", name)
            if m:
                blocks.add("minecraft:" + m.group(1))
    return sets, templates, worldgen, blocks


def chunks_per_occurrence(placement):
    """spacing^2 / frequency, or None for a placement that is not a random spread.

    `strongholds` is `concentric_rings` -- 128 of them on rings around the origin, with no
    spacing at all -- so it gets no derived density and the engine falls back to its
    curated access number alone.
    """
    if placement.get("type") != "minecraft:random_spread":
        return None
    spacing = placement.get("spacing")
    if not spacing:
        return None
    frequency = placement.get("frequency") or 1.0
    return spacing * spacing / frequency


def _nbt_reader(raw):
    """A minimal big-endian NBT reader, enough to walk a structure template.

    Deliberately in this script rather than reusing `mc-nbt`: the snapshot is generated by
    one standalone Python file with one drift check, and reaching into a Kotlin module to
    refresh a committed text file would make regenerating it a build step.
    """
    import struct

    class R:
        def __init__(self, buf):
            self.b, self.i = buf, 0

        def u1(self):
            v = self.b[self.i]; self.i += 1; return v

        def n(self, fmt, size):
            v = struct.unpack_from(fmt, self.b, self.i)[0]; self.i += size; return v

        def string(self):
            ln = self.n(">H", 2)
            v = self.b[self.i:self.i + ln].decode("utf-8", "replace"); self.i += ln; return v

        def payload(self, t):
            if t == 1: return self.n(">b", 1)
            if t == 2: return self.n(">h", 2)
            if t == 3: return self.n(">i", 4)
            if t == 4: return self.n(">q", 8)
            if t == 5: return self.n(">f", 4)
            if t == 6: return self.n(">d", 8)
            if t == 7:
                ln = self.n(">i", 4); self.i += ln; return None
            if t == 8: return self.string()
            if t == 9:
                et, ln = self.u1(), self.n(">i", 4)
                return [self.payload(et) for _ in range(ln)]
            if t == 10:
                out = {}
                while True:
                    tt = self.u1()
                    if tt == 0: return out
                    # Name first, THEN payload, and the two lines are not cosmetic:
                    # `out[self.string()] = self.payload(tt)` reads the payload before the
                    # name, because Python evaluates an assignment's right-hand side first.
                    # That misaligns the stream from the first tag onward and surfaces much
                    # later as "unknown NBT tag 0" somewhere innocent.
                    name = self.string()
                    out[name] = self.payload(tt)
            if t == 11:
                ln = self.n(">i", 4); self.i += 4 * ln; return None
            if t == 12:
                ln = self.n(">i", 4); self.i += 8 * ln; return None
            raise ValueError(f"unknown NBT tag {t}")

    r = R(raw)
    if r.u1() != 10:
        raise ValueError("structure template is not a root compound")
    r.string()
    return r.payload(10)


def template_block_counts(raw):
    """block id -> how many times this one template places it.

    The palette names the blocks; each entry in `blocks` carries a `state` index into it.
    Membership only needed the palette, which is why the original scan was a regex — but a
    count needs the placements, and those are only readable with a real parse (MCO-513).

    Templates may carry `palettes` (several alternative palettes) instead of `palette`; the
    first is taken, since they are cosmetic variants of the same building with the same
    block counts.
    """
    if raw[:2] == b"\x1f\x8b":
        raw = gzip.decompress(raw)
    root = _nbt_reader(raw)

    palette = root.get("palette")
    if palette is None:
        palettes = root.get("palettes") or []
        palette = palettes[0] if palettes else None
    if not palette:
        return {}

    names = [(entry or {}).get("Name") for entry in palette]
    counts = defaultdict(int)
    for entry in root.get("blocks") or []:
        idx = (entry or {}).get("state")
        if idx is None or not (0 <= idx < len(names)):
            continue
        name = names[idx]
        # Air is a placement like any other in the format and a block in no useful sense.
        if name and "/" not in name and not name.endswith("air"):
            counts[name] += 1
    return counts


def palette_blocks(raw):
    """The block ids a structure template places.

    A template stores each palette entry's id as an NBT string; scanning the (optionally
    gzipped) bytes for `minecraft:...` runs enumerates them without a full NBT parse,
    which is all the membership question needs. Ids containing a slash are loot-table and
    similar references, not blocks.
    """
    if raw[:2] == b"\x1f\x8b":
        raw = gzip.decompress(raw)
    return {m.decode("ascii") for m in re.findall(rb"minecraft:[a-z0-9_/.]+", raw)
            if b"/" not in m}


# Subtrees that *test* blocks rather than place them. A placed feature's `placement` holds
# its filters -- `would_survive` naming `minecraft:birch_sapling` is a check that a birch
# could grow there, not a sapling lying on the ground -- and the same predicates turn up
# inside features (`can_replace`, an ore's `target`). Taking them as placements said every
# sapling and `attached_melon_stem` was natural (MCO-600).
PREDICATE_TYPES = {
    "minecraft:" + t for t in (
        "all_of", "any_of", "not", "true", "matching_blocks", "matching_block_tag",
        "matching_fluids", "would_survive", "solid", "replaceable", "has_sturdy_face",
        "inside_world_bounds", "unobstructed", "block_match", "blockstate_match",
        "tag_match", "random_block_match", "random_blockstate_match", "always_true",
    )
}

# Keys whose value names blocks without placing them, or is not a block at all. Every one
# was found by listing the keys a block id sits under in a real jar (MCO-600):
#   type        -- a feature or decorator type; `minecraft:beehive` is one, and so are
#                  `cocoa`, `bamboo` and `blue_ice`. Those go through CODE_PLACED instead.
#   noise, random_name -- a noise id or a random seed's name; `minecraft:calcite` is both.
#   the rest    -- what a feature may grow on, replace, or spread next to.
NOT_PLACED_KEYS = {
    "placement", "type", "noise", "random_name",
    "can_be_placed_on", "valid_blocks", "valid_base_block", "target",
    "accepted_neighbors", "muddy_roots_in", "can_replace", "can_place_on", "replaceable",
    "predicate", "predicates", "allowed_placement", "can_grow_through",
}

# Keys that only ever hold a reference to another feature, never a block. A placed feature
# called `minecraft:cactus` places the cactus feature; the string is not the block.
REFERENCE_KEYS = {"feature", "features", "default"}

# Natural, and held back on purpose (MCO-600). The cost model prices a natural block as one
# ordinary swing, with no rarity, so listing a block the world places *rarely* makes it as
# cheap as dirt. Raw iron blocks are real -- ore veins place them -- but reading them as
# natural priced raw iron at 0.011 min and moved about a hundred iron and copper items.
# Each block here moved prices when it was let in, and is in this list for that reason alone:
#
#   raw_iron_block, raw_copper_block  ore veins        2.75 -> 0.05, and all of iron with it
#   bone_block                        fossils          1.70 -> 0.05, bone meal and two dyes
#   glowstone                         Nether ceilings  4.25 -> 0.05
#   creaking_heart                    pale oak trunks  105  -> 0.05, and resin with it
#   brittle_ice                       crevasses        MCO-712 pinned the blue-ice transform
#   cobblestone                       dungeon floors   same price, but read "break cobblestone"
#
# They are written to the snapshot's [rare] section, which the gate does not read, so the
# fact is kept: rarity is a separate question (MCO-525/526), and this list is its stand-in.
RARE_NATURAL = {
    "minecraft:" + b for b in (
        "raw_iron_block", "raw_copper_block", "bone_block", "glowstone", "creaking_heart",
        "brittle_ice", "cobblestone",
    )
}

# Feature and tree-decorator *types* whose code places blocks the JSON never names. This is
# the curated half, and it is small on purpose: a type only counts when a feature some biome
# reaches has it, so the jar still decides whether the block is natural.
#
# Each entry was checked against the Minecraft Wiki's feature and block pages (MCO-600), not
# recalled. Blocks without block loot are left out (bedrock, fire, the spawner): the gate only
# ever asks about a loot table's block.
#
# Two blocks these types place are left out ON PURPOSE, and they are the same argument as
# `pile_hay`. A dungeon's `chest` and an End spike's `iron_bars` cage are generated, but both
# have recipes, and listing them would make "break a chest" mining rather than picking up
# something crafted -- one dungeon would price every chest in the game. They are loot-room
# furniture, which is what structure membership is for, not something the ground is made of.
CODE_PLACED = {
    "minecraft:" + kind: tuple("minecraft:" + b for b in placed)
    for kind, placed in {
        # Features.
        "vines": ("vine",),                                   # wiki: Vines (feature)
        "freeze_top_layer": ("ice", "snow"),                  # wiki: Freeze Top Layer
        "underwater_magma": ("magma_block",),                 # wiki: Magma Block, Generation
        "blue_ice": ("blue_ice",),                            # wiki: Blue Ice, Generation
        "bamboo": ("bamboo", "podzol"),                       # wiki: Configured feature, podzol disk
        "chorus_plant": ("chorus_plant", "chorus_flower"),    # wiki: Chorus Flower, Generation
        "end_island": ("end_stone",),                         # wiki: End Island
        "end_spike": ("obsidian",),                           # wiki: End spike (not iron_bars, above)
        "monster_room": ("cobblestone", "mossy_cobblestone"), # wiki: Monster Room (not chest, above)
        "fossil": ("bone_block", "coal_ore", "diamond_ore", "deepslate_diamond_ore"),  # wiki: Fossil
        # A catalyst's charge spreads sculk and grows sensors and shriekers out of it.
        "sculk_patch": ("sculk", "sculk_sensor", "sculk_shrieker"),  # wiki: Sculk Patch, Sculk Sensor
        # "consist of coral blocks, coral, coral fans and sea pickles" -- wiki: Coral Reef.
        **{
            kind: tuple(
                f"{colour}_coral{part}"
                for colour in ("tube", "brain", "bubble", "fire", "horn")
                for part in ("_block", "", "_fan")
            ) + ("sea_pickle",)
            for kind in ("coral_tree", "coral_claw", "coral_mushroom")
        },
        # Before 26.3 the dripstone features were code; 26.3 made them `speleothem` types
        # that name their blocks. Kept so an older jar still regenerates the same set.
        **{
            kind: ("dripstone_block", "pointed_dripstone")    # wiki: Dripstone Block, Pointed Dripstone
            for kind in ("large_dripstone", "dripstone_cluster", "pointed_dripstone")
        },
        # Likewise the nether vines, which 26.3 turned into named block columns.
        "twisting_vines": ("twisting_vines", "twisting_vines_plant"),  # wiki: Twisting Vines
        "weeping_vines": ("weeping_vines", "weeping_vines_plant"),     # wiki: Weeping Vines
        # Tree decorators.
        "trunk_vine": ("vine",),                              # wiki: Vines, on jungle trunks
        "leave_vine": ("vine",),                              # wiki: Vines, on canopy edges
        "cocoa": ("cocoa",),                                  # wiki: Cocoa Beans, on jungle logs
        "beehive": ("bee_nest",),                             # wiki: Bee Nest, Generation
        "creaking_heart": ("creaking_heart",),                # wiki: Creaking Heart
        "pale_moss": ("pale_hanging_moss",),                  # wiki: Pale Hanging Moss
        # 26.x poplars and fallen poplar logs carry `{"type": "minecraft:shelf_mushroom",
        # "probability": ...}` and nothing else: the decorator's code picks the block (MCO-849).
        "shelf_mushroom": ("shelf_mushroom",),
    }.items()
}

# Blocks a natural block turns into *in place*, through a block-state change the jar drives from
# code or a timeline rather than from worldgen. Worldgen places the left-hand block and never
# names the right-hand one, so the walk cannot reach it; listing it here says "if the world
# places this, it also has that". Only applied when the left-hand block is itself natural.
#
#   closed_eyeblossom -> open_eyeblossom   the pale garden's flowers open every night, as the
#                                          `eyeblossom_open` track in `timeline/day` (MCO-849)
BECOMES_IN_PLACE = {
    "minecraft:closed_eyeblossom": ("minecraft:open_eyeblossom",),
}


def _doc_index(worldgen):
    """{"minecraft:<id>": [docs]} over every folder a string reference can point into."""
    index = defaultdict(list)
    for path, doc in worldgen.items():
        m = re.match(r"data/minecraft/worldgen/([a-z_]+)/(.+)\.json$", path)
        if m and m.group(1) not in ("biome", "noise_settings"):
            index["minecraft:" + m.group(2)].append(doc)
    return index


def _walk(roots, index, blocks):
    """Every block reached from `roots`, plus every feature or decorator type met on the way.

    A string under a reference key (`feature`, `default`) is a reference and is followed.
    Anywhere else it is a block when the jar has block loot for it, and a reference only
    otherwise. The order matters: `blue_ice` and `cactus` are features as well as blocks, and
    following a block id as a feature could reach one no biome asks for.

    Block states are `{"Name": ...}` before 26.3 and `{"id": ...}` or a bare string after;
    the bare string is why the walk asks the loot registry rather than the shape.
    """
    found, types = set(), set()
    seen = set()
    # A root is a biome's placed-feature id or a whole document, never a block.
    stack = [(root, "feature") for root in roots]
    while stack:
        node, key = stack.pop()
        if isinstance(node, dict):
            kind = node.get("type")
            if kind in PREDICATE_TYPES or "predicate_type" in node:
                continue
            if isinstance(kind, str):
                types.add(kind)
            for k, v in node.items():
                if k not in NOT_PLACED_KEYS:
                    stack.append((v, k))
        elif isinstance(node, list):
            stack.extend((v, key) for v in node)
        elif isinstance(node, str):
            ref = node if ":" in node else "minecraft:" + node
            if key not in REFERENCE_KEYS and ref in blocks:
                found.add(ref)
                continue
            for doc in index.get(ref, ()):
                if id(doc) not in seen:
                    seen.add(id(doc))
                    stack.append((doc, ""))
    return found, types


def natural_blocks(worldgen, blocks):
    """-> ({terrain block ids}, {feature block ids}, {reached feature/decorator types})

    Two different claims, kept apart because they answer different questions:

      * **terrain** -- what the ground is *made of*, from the surface rules in
        `noise_settings`. This is where a badlands' terracotta lives, and it is the half
        MCO-527 needs: breaking it is mining, not re-collecting something placed.
      * **features** -- what worldgen scatters into it: ores, disks, vegetation, trees.

    ## Only features a biome actually asks for

    The feature folder holds more than the wild world. It also holds the decoration that
    *structures* place -- `pile_hay` and `pile_pumpkin` are village dressing, not something
    growing in a field. Taking the folder wholesale said hay bales lie around for free,
    which made wheat cost 0.01 min by breaking one and unpacking it: MCO-317's "route a
    common item through an unpack chain" in a new place.

    The discriminator is derived rather than a list of exceptions. **A feature is wild when
    some biome reaches it.** Every `biome/*.json` carries a `features` array of placed-feature
    ids, and the walk follows every id from there, as far as it goes.

    ## As far as it goes (MCO-600)

    The first version followed one hop -- biome, placed feature, configured feature -- and
    stopped. Trees and most flowers sit behind a `random_selector` or a
    `weighted_random_selector` that names further placed features by id, so every log but oak
    and cherry, most flowers, the corals and the mushroom blocks were missing. 26.3 added more
    hops still: providers and surface rules moved into folders of their own, referenced by id.

    ## Known gap

    One rule rather than a general failure: `minecraft:bandlands` is a surface-rule type whose
    terracotta palette lives in code, not in the JSON. So plain, white and orange terracotta
    appear here and the four banded colours (red, yellow, brown, light gray) do not. Dyed
    terracotta is crafted from plain terracotta, so pricing the plain block prices the rest
    through the chain.
    """
    index = _doc_index(worldgen)
    noise = [v for k, v in worldgen.items() if "/noise_settings/" in k]
    wild = [
        feature
        for k, biome in worldgen.items() if "/biome/" in k
        for step in biome.get("features", []) or []
        for feature in step
    ]

    terrain, _ = _walk(noise, index, blocks)
    features, types = _walk(wild, index, blocks)
    for kind in types:
        features.update(b for b in CODE_PLACED.get(kind, ()) if b in blocks)
    for found in (terrain, features):
        for source, became in BECOMES_IN_PLACE.items():
            if source in found:
                found.update(b for b in became if b in blocks)

    # Air is a block state in the format and a block in no useful sense.
    return (
        {b for b in terrain if not b.endswith("air")},
        {b for b in features if not b.endswith("air")},
        types,
    )


def build(version, manifest, jar_path=None):
    if jar_path:
        with open(jar_path, "rb") as f:
            jar = f.read()
    else:
        jar = server_jar(version, manifest)
    sets, templates, worldgen, blocks = read_jar(jar)
    if not sets:
        raise SystemExit(f"{version} ships no worldgen/structure_set data (pre-1.20?)")

    placement = {}
    for name in sorted(sets):
        p = sets[name].get("placement", {})
        placement[name] = (chunks_per_occurrence(p), p.get("type", "").split(":")[-1])

    membership = defaultdict(set)
    # (block, set) -> the most of that block any ONE template of the set places.
    #
    # **Max per template, not a sum and not a mean** (MCO-513). A structure is assembled
    # from a subset of its templates, so summing every template in `village/` counts five
    # biome variants of every house and says a village holds a hundred campfires. A mean
    # is worse in the other direction: it divides the library's bookshelves across the
    # blacksmith and the shepherd's hut, neither of which has any.
    #
    # Max answers the question a player actually asks — "if I go there and find the
    # building with the most of these, how many do I get" — because that is what they do:
    # you raid the library for bookshelves, not an average house. It is also the
    # conservative direction, since a smaller count makes the block dearer, matching the
    # bias already stated for membership at the top of the file.
    counts = defaultdict(int)
    for path, raw in templates.items():
        structure_set = FAMILY_TO_SET.get(path.split("/")[0])
        if structure_set is None:
            continue
        for block in palette_blocks(raw):
            membership[block].add(structure_set)
        try:
            per_template = template_block_counts(raw)
        except Exception as e:  # a template we cannot parse must not lose its membership
            print(f"  warning: could not count {path}: {e}", file=sys.stderr)
            continue
        for block, n in per_template.items():
            key = (block, structure_set)
            if n > counts[key]:
                counts[key] = n

    return version, placement, membership, counts, len(templates), natural_blocks(worldgen, blocks)


def write(version, placement, membership, counts, template_count):
    os.makedirs(os.path.dirname(DEST), exist_ok=True)
    with open(DEST, "w") as f:
        f.write(
            "# Structure density and block membership, derived from the Minecraft server jar.\n"
            "# Regenerate with webapp/scripts/dump-structure-density.py -- do not hand-edit.\n"
            "#\n"
            "# Placements have not moved across 1.20 -> 26.2 (20 sets, 0 changed), and 1.18/1.19\n"
            "# ship no structure data at all, so ONE snapshot serves every version Seam ingests.\n"
            "# Pre-1.20 versions using these numbers is an assumption, not a measurement: their\n"
            "# placements were compiled in rather than shipped as data and cannot be read back.\n"
            "#\n"
            "# Membership is NOT version-stable the way placement is -- it grows as structures are\n"
            "# added (trial chambers at 1.21 touched 49 blocks). The newest version is snapshotted\n"
            "# deliberately: a block listed under a structure that an older version lacks is priced\n"
            "# as findable when it is not, which makes it dearer and so is the conservative error.\n"
            f"#\n"
            f"# Seven structure sets are generated in code rather than from templates and so\n"
            f"# contribute no membership: buried_treasures, desert_pyramids, jungle_temples,\n"
            f"# mineshafts, ocean_monuments, strongholds, swamp_huts. A block found only in those\n"
            f"# keeps the unstructured default, which is the behaviour it had before this file.\n"
            f"version={version}\n"
            f"templates={template_count}\n"
            "\n"
            "[placement]\n"
            "# structure_set|chunks_searched_per_occurrence|placement_type\n"
        )
        for name, (chunks, kind) in sorted(placement.items()):
            f.write(f"{name}|{'' if chunks is None else f'{chunks:g}'}|{kind}\n")

        f.write("\n[membership]\n# block_id|structure_sets\n")
        for block in sorted(membership):
            f.write(f"{block}|{','.join(sorted(membership[block]))}\n")

        f.write(
            "\n[counts]\n"
            "# block_id|structure_set:blocks_per_visit,...\n"
            "# The MOST of this block any single template of that set places -- what one visit\n"
            "# to the best building for it yields. Replaces a flat BLOCKS_PER_VISIT=8 for every\n"
            "# block in every structure (MCO-513). A block absent here keeps that default: the\n"
            "# seven code-generated sets listed above place no templates, so a stronghold\n"
            "# library's bookshelves are NOT counted and never will be from this source.\n"
        )
        by_block = defaultdict(dict)
        for (block, structure_set), n in counts.items():
            by_block[block][structure_set] = n
        for block in sorted(by_block):
            pairs = ",".join(f"{s}:{n}" for s, n in sorted(by_block[block].items()))
            f.write(f"{block}|{pairs}\n")

    return DEST


def write_natural(version, terrain, features):
    """Write the natural-blocks snapshot (MCO-527)."""
    os.makedirs(os.path.dirname(NATURAL_DEST), exist_ok=True)
    with open(NATURAL_DEST, "w") as f:
        f.write(
            "# Blocks that world generation places, derived from the Minecraft server jar.\n"
            "# Regenerate with webapp/scripts/dump-structure-density.py -- do not hand-edit.\n"
            "#\n"
            "# Answers one question: is breaking this block *mining*, or is it re-collecting\n"
            "# something a player put down? A beacon is only ever placed. Terracotta is what a\n"
            "# badlands is made of. Before this file the model could not tell them apart and\n"
            "# treated any craftable block as re-collection, which removed mining terracotta as\n"
            "# an option entirely (MCO-527).\n"
            "#\n"
            "# [terrain]  the surface rules -- what the ground is made of.\n"
            "# [feature]  what worldgen puts into it: ores, disks, vegetation, trees.\n"
            "# Both count as natural; they are kept apart because they are different claims and\n"
            "# a later reader may want only one.\n"
            "#\n"
            "# KNOWN GAP, and it is one rule rather than a general failure: `minecraft:bandlands`\n"
            "# is a surface-rule type whose terracotta palette lives in code, not in the JSON. So\n"
            "# plain, white and orange terracotta are listed and the four banded colours (red,\n"
            "# yellow, brown, light gray) are not. Dyed terracotta is crafted from plain, so the\n"
            "# chain prices them correctly anyway -- but a reader looking for red_terracotta here\n"
            "# and not finding it is seeing a limit of the data, not a bug in the extraction.\n"
            "#\n"
            "# Structure-placed blocks are NOT here: they are membership in structure-density.txt,\n"
            "# where they carry a rarity as well. A block in a structure and nowhere else is\n"
            "# findable but not natural, and the two are priced differently. So `cobweb` (built by\n"
            "# mineshaft code) and `crying_obsidian` (ruined portals, bastions) are absent by\n"
            "# design, and so are a dungeon's `chest` and an End spike's `iron_bars`.\n"
            "#\n"
            "# How it is read (MCO-600): from every biome's features and the surface rules, every\n"
            "# feature, provider and rule they name is followed, as far as it goes. Blocks a filter\n"
            "# only tests for (a sapling in `would_survive`) do not count. Feature types whose code\n"
            "# places blocks the JSON never names (vines, coral, sculk, fossils, bee nests, ...) come\n"
            "# from a short curated map in the script, and count only when a biome reaches that\n"
            "# type. A block a natural one turns into in place (an eyeblossom opening at night) is\n"
            "# listed with it. Only blocks with block loot are listed: that is all the gate asks about.\n"
            f"version={version}\n"
        )
        f.write("\n[terrain]\n")
        for block in sorted(terrain - RARE_NATURAL):
            f.write(f"{block}\n")
        f.write("\n[feature]\n")
        for block in sorted(features - terrain - RARE_NATURAL):
            f.write(f"{block}\n")
        f.write(
            "\n[rare]\n"
            "# Natural, but placed rarely, and held back: the gate prices a natural block as one\n"
            "# swing, with no rarity. NaturalBlocks does not read this section. See RARE_NATURAL\n"
            "# in the script for what each one moved when it was let in.\n"
        )
        for block in sorted((terrain | features) & RARE_NATURAL):
            f.write(f"{block}\n")
    return NATURAL_DEST


def committed_placements():
    """The [placement] section of the snapshot on disk, as {set: (chunks, kind)}."""
    out, section = {}, ""
    with open(DEST) as f:
        for raw in f:
            line = raw.strip()
            if not line or line.startswith("#"):
                continue
            if line.startswith("["):
                section = line.strip("[]")
                continue
            if section == "placement":
                set_name, chunks, kind = line.split("|")
                out[set_name] = (float(chunks) if chunks else None, kind)
    return out


def check(version, manifest, jar_path=None):
    """Exit non-zero when a jar disagrees with what is committed.

    Run this when a new Minecraft version is ingested. It is the half of the scheme a unit
    test cannot do cheaply, and it is what catches a structure set being *added* -- which is
    the real maintenance risk, since no placement has changed since 1.20 but trial chambers
    did appear at 1.21.
    """
    _, fresh, _, _, _, _ = build(version, manifest, jar_path)
    old = committed_placements()

    added = sorted(set(fresh) - set(old))
    removed = sorted(set(old) - set(fresh))
    changed = sorted(s for s in set(fresh) & set(old) if fresh[s] != old[s])

    if not (added or removed or changed):
        print(f"{version} agrees with the committed snapshot ({len(old)} structure sets)")
        return 0

    for s in added:
        print(f"  ADDED    {s}: {fresh[s]}")
    for s in removed:
        print(f"  REMOVED  {s}: was {old[s]}")
    for s in changed:
        print(f"  CHANGED  {s}: {old[s]} -> {fresh[s]}")
    print(f"\n{version} disagrees with the snapshot. Re-run without --check to refresh it.")
    return 1


if __name__ == "__main__":
    flags = {a for a in sys.argv[1:] if a.startswith("--")}
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    checking = "--check" in flags
    # `--natural-only` refreshes natural-blocks.txt and leaves structure-density.txt alone,
    # so a fix to one snapshot does not move prices through the other in the same change.
    natural_only = "--natural-only" in flags
    # `--jar=<path>` reads a server jar already on disk instead of downloading it. The
    # version argument still names it, for the snapshot's version line.
    jar_path = next((a.split("=", 1)[1] for a in flags if a.startswith("--jar=")), None)

    requested = args[0] if args else None
    latest, manifest = newest_release()
    version = requested or latest
    if requested and requested != latest:
        sys.stderr.write(f"note: {latest} is the newest release; using {requested}\n")

    if checking:
        raise SystemExit(check(version, manifest, jar_path))

    version, placement, membership, counts, templates, natural = build(version, manifest, jar_path)
    terrain, features, _ = natural
    natural_path = write_natural(version, terrain, features)
    if natural_only:
        print(f"natural blocks: {len(terrain)} terrain, {len(features)} from features, "
              f"{len(terrain | features)} distinct")
        print(f"wrote {os.path.relpath(natural_path)}")
        raise SystemExit(0)
    path = write(version, placement, membership, counts, templates)
    derived = sum(1 for c, _ in placement.values() if c is not None)
    counted = len({block for block, _ in counts})
    print(f"version {version}: {len(placement)} structure sets ({derived} with a derived density), "
          f"{len(membership)} blocks from {templates} templates, {counted} with a counted "
          f"blocks-per-visit")
    print(f"natural blocks: {len(terrain)} terrain, {len(features)} from features, "
          f"{len(terrain | features)} distinct")
    print(f"wrote {os.path.relpath(path)}")
    print(f"wrote {os.path.relpath(natural_path)}")
