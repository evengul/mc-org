"""Builds mc-data/src/main/resources/stack-sizes/1.18-1.20.4.tsv (MCO-706).

Usage:
    python3 -I build_stack_size_table.py <jars-dir> <prismarine-dir> <out-tsv>

<jars-dir>/<version>/out/reports/ must hold the output of Mojang's data generator for every
version from 1.18 to 1.20.5:

    java -Xmx512m -DbundlerMainClass=net.minecraft.data.Main -jar server.jar --reports --output out

<prismarine-dir>/<version>/items.json is PrismarineJS minecraft-data's
data/pc/<version>/items.json for 1.18 and 1.20.3, the independent check.

Versions before 1.20.5 never wrote item components, so they have no vanilla stack size. They will
never change either, so their stack sizes are this fixed table rather than code: vanilla 1.20.5's
items.json, the earliest version that has one, keyed to every id in the 1.18-1.20.4 item
registries. Ids that were renamed by 1.20.5 take their new name's value. The table is written
once; this script is kept so the derivation can be re-run and checked, not because it should
ever need to be.
"""
import json
import os
import sys
from collections import Counter

jars, prism, out = sys.argv[1:4]

TABLE_VERSIONS = ["1.18", "1.18.1", "1.18.2", "1.19", "1.19.1", "1.19.2", "1.19.3", "1.19.4",
                  "1.20", "1.20.1", "1.20.2", "1.20.3", "1.20.4"]

# Old id -> its name in 1.20.5. Every one of them is in the registry of some table version and
# absent from 1.20.5's; the script fails if that set ever differs from these keys.
RENAMED = {
    "minecraft:grass": "minecraft:short_grass",                        # 1.20.3
    "minecraft:scute": "minecraft:turtle_scute",                       # 1.20.5
    "minecraft:pottery_shard_archer": "minecraft:archer_pottery_sherd",    # 1.20 (23w16a)
    "minecraft:pottery_shard_arms_up": "minecraft:arms_up_pottery_sherd",
    "minecraft:pottery_shard_prize": "minecraft:prize_pottery_sherd",
    "minecraft:pottery_shard_skull": "minecraft:skull_pottery_sherd",
}


def registry(version):
    with open(os.path.join(jars, version, "out/reports/registries.json")) as f:
        return set(json.load(f)["minecraft:item"]["entries"].keys())


def stack_sizes_1_20_5():
    with open(os.path.join(jars, "1.20.5", "out/reports/items.json")) as f:
        items = json.load(f)
    sizes = {}
    for item_id, entry in items.items():
        for component in entry["components"]:
            if component["type"] == "minecraft:max_stack_size":
                sizes[item_id] = component["value"]
    return sizes


registries = {v: registry(v) for v in TABLE_VERSIONS}
union = set().union(*registries.values())
vanilla = stack_sizes_1_20_5()

not_in_1_20_5 = {i for i in union if i not in vanilla}
if not_in_1_20_5 != set(RENAMED):
    sys.exit(f"ids missing from 1.20.5 changed: {sorted(not_in_1_20_5 ^ set(RENAMED))}")

table = {i: vanilla.get(i, vanilla.get(RENAMED.get(i))) for i in union}

for version in ["1.18", "1.20.3"]:
    with open(os.path.join(prism, version, "items.json")) as f:
        prismarine = {"minecraft:" + e["name"]: e["stackSize"] for e in json.load(f)}
    reg = registries[version]
    print(f"PrismarineJS {version}: {len(prismarine)} items, {len(reg)} in the vanilla registry")
    print(f"  only in PrismarineJS: {sorted(set(prismarine) - reg)}")
    print(f"  only in vanilla: {sorted(reg - set(prismarine))}")
    print(f"  disagreements (id, table, PrismarineJS): "
          f"{sorted((i, table[i], prismarine[i]) for i in reg & set(prismarine) if table[i] != prismarine[i])}")

print(f"table: {len(table)} ids, {dict(Counter(table.values()))}")
with open(out, "w") as f:
    for item_id in sorted(table):
        f.write(f"{item_id}\t{table[item_id]}\n")
