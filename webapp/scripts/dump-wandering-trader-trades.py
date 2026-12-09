#!/usr/bin/env python3
"""Refresh the wandering-trader snapshot the cost model prices a trader's trades with.

A wandering trader does not offer every trade it knows. From 26.1 the jar says how it picks:
`data/minecraft/trade_set/wandering_trader/<pool>.json` names a pool (a `villager_trade` tag)
and an `amount`, and the trader draws `amount` trades from each pool. The draw is uniform and
without replacement (`AbstractVillager.addOffersFromTradeSet`: no weights, and a pool's
`allow_duplicates` is false unless the file says otherwise), so one trade's chance of being on
offer at a visit is `amount / pool size`. 26.4: 5 of 80 common trades (6.25%), 2 of 16
uncommon ones (12.5%), and 2 of 6 things it buys. A trader that offers a trade sells it up to
its `max_uses` times, so one visit is worth that many transactions.

This is the half of the price that is in the data. The other half, how long a trader takes to
turn up, is in code rather than data and is a constant in the engine's EffortTable.

## Why a committed snapshot rather than an ingestion step

Same reasons as dump-structure-density.py. The pools barely move between versions (26.2 has 97
trades against 102 on 26.4, every one of them still present), versions before 26.1 have no
trade data at all, and the cost model needs the numbers in mc-engine, which reads no database.

Usage:
    scripts/dump-wandering-trader-trades.py                       # newest release from Mojang
    scripts/dump-wandering-trader-trades.py 26.2                  # a specific version
    scripts/dump-wandering-trader-trades.py 26.4 --jar=/path/server.jar   # a jar already on disk
    scripts/dump-wandering-trader-trades.py 26.4 --jar=... --print        # print, don't write
"""
import io
import json
import os
import re
import sys
import urllib.request
import zipfile

MANIFEST = "https://launchermeta.mojang.com/mc/game/version_manifest_v2.json"

DEST = os.path.join(
    os.path.dirname(os.path.abspath(__file__)),
    "..", "mc-engine", "src", "main", "resources", "minecraft", "wandering-trader-trades.txt",
)

TRADE_SET = re.compile(r"data/minecraft/trade_set/wandering_trader/([a-z_]+)\.json$")
TAG = "data/minecraft/tags/villager_trade/{}.json"
TRADE = "data/minecraft/villager_trade/{}.json"

# `VillagerTrade.CODEC`'s default for an absent `max_uses` (26.4: `iconst_4`).
DEFAULT_MAX_USES = 4


def newest_release(manifest):
    return manifest["latest"]["release"]


def server_jar(version, manifest):
    url = next(v["url"] for v in manifest["versions"] if v["id"] == version)
    meta = json.load(urllib.request.urlopen(url))
    sys.stderr.write(f"downloading server jar for {version} ...\n")
    return urllib.request.urlopen(meta["downloads"]["server"]["url"]).read()


def data_jar(jar_bytes):
    """The nested META-INF/versions jar, where the data lives; the jar itself if there is none."""
    outer = zipfile.ZipFile(io.BytesIO(jar_bytes))
    nested = [n for n in outer.namelist() if re.match(r"META-INF/versions/.*/server-.*\.jar$", n)]
    return zipfile.ZipFile(io.BytesIO(outer.read(nested[0]))) if nested else outer


def tag_values(z, tag, seen=()):
    """A villager_trade tag's trade ids, with nested `#tag` references expanded."""
    if tag in seen:
        raise SystemExit(f"tag cycle through {tag}")
    doc = json.loads(z.read(TAG.format(tag.removeprefix("minecraft:"))))
    out = []
    for value in doc["values"]:
        if isinstance(value, dict):
            if not value.get("required", True):
                continue
            value = value["id"]
        if value.startswith("#"):
            out.extend(tag_values(z, value[1:], seen + (tag,)))
        else:
            out.append(value)
    return out


def max_uses(z, trade_id):
    """How many times one trader sells this trade before it locks."""
    doc = json.loads(z.read(TRADE.format(trade_id.removeprefix("minecraft:"))))
    uses = doc.get("max_uses", DEFAULT_MAX_USES)
    if not isinstance(uses, (int, float)) or uses != int(uses) or uses < 1:
        raise SystemExit(f"{trade_id}: max_uses {uses!r} is not a constant; the snapshot assumes one")
    return int(uses)


def build(jar_bytes):
    """-> ({pool: (amount, size)}, {trade stem: (pool, max uses)})"""
    z = data_jar(jar_bytes)
    pools, trades = {}, {}
    for name in sorted(z.namelist()):
        m = TRADE_SET.match(name)
        if not m:
            continue
        pool = m.group(1)
        doc = json.loads(z.read(name))
        amount = doc["amount"]
        # 26.2 writes `2.0`, 26.4 writes `2`; a number provider object would be a range.
        if not isinstance(amount, (int, float)) or amount != int(amount):
            raise SystemExit(f"{name}: amount {amount!r} is not a constant; the snapshot assumes one")
        amount = int(amount)
        if doc.get("allow_duplicates", False):
            raise SystemExit(f"{name}: allow_duplicates draws with replacement; amount/size is wrong")
        members = doc["trades"]
        if isinstance(members, str) and members.startswith("#"):
            ids = tag_values(z, members[1:])
        elif isinstance(members, list):
            ids = members
        else:
            raise SystemExit(f"{name}: unreadable trades {members!r}")
        for trade_id in ids:
            stem = trade_id.removeprefix("minecraft:").removeprefix("wandering_trader/")
            if stem in trades:
                raise SystemExit(f"{stem} is in two pools ({trades[stem][0]}, {pool})")
            trades[stem] = (pool, max_uses(z, trade_id))
        pools[pool] = (amount, len(ids))
    if not pools:
        raise SystemExit("no trade_set/wandering_trader files: the jar predates 26.1")
    return pools, trades


def render(version, pools, trades):
    lines = [
        "# Which trades a wandering trader offers, derived from the Minecraft server jar.",
        "# Regenerate with webapp/scripts/dump-wandering-trader-trades.py -- do not hand-edit.",
        "#",
        "# A trader draws `amount` trades from each pool, uniformly and without replacement, so a",
        "# trade's chance of being on offer at one visit is amount / size. No version before 26.1",
        "# has trade data. Older 26.x pools are slightly smaller (26.2: 97 trades, 26.4: 102, none",
        "# removed), so their chances are a few percent higher than these; the newest version is",
        "# snapshotted, and a trade missing here is priced at the rarest pool's chance and one use.",
        "#",
        f"# max_uses is how many times one trader sells the trade; absent in the jar means {DEFAULT_MAX_USES}.",
        f"version={version}",
        "",
        "[pool]",
        "# pool|amount|size",
    ]
    lines += [f"{pool}|{amount}|{size}" for pool, (amount, size) in sorted(pools.items())]
    lines += ["", "[trade]", "# trade|pool|max_uses"]
    lines += [f"{stem}|{pool}|{uses}" for stem, (pool, uses) in sorted(trades.items())]
    return "\n".join(lines) + "\n"


if __name__ == "__main__":
    flags = [a for a in sys.argv[1:] if a.startswith("--")]
    args = [a for a in sys.argv[1:] if not a.startswith("--")]
    jar_path = next((f.split("=", 1)[1] for f in flags if f.startswith("--jar=")), None)
    if jar_path:
        if not args:
            raise SystemExit("--jar needs the version it is, as the first argument")
        version, jar_bytes = args[0], open(jar_path, "rb").read()
    else:
        manifest = json.load(urllib.request.urlopen(MANIFEST))
        version = args[0] if args else newest_release(manifest)
        jar_bytes = server_jar(version, manifest)
    text = render(version, *build(jar_bytes))
    if "--print" in flags:
        sys.stdout.write(text)
    else:
        with open(DEST, "w") as out:
            out.write(text)
        sys.stderr.write(f"wrote {os.path.normpath(DEST)}\n")
