# MnA Proposed Fixes

An unofficial Forge addon for **Mana and Artifice 4.0.1 and later** (Minecraft 1.20.1). It tidies up after compass and ritual searches that are cut short, lets the Thaumaturgic Compass's "New Generation Only" mode look for places nobody has visited yet, records where a found structure really is, and adds several smaller fixes.

The addon changes MnA only through Mixins, at runtime. This repository contains no MnA code or assets. It is a stopgap for players and packs, and an open invitation to MnA's developer: if anything here is useful, please take it. Each section says what the addon does and which MnA code it patches.

Not affiliated with or endorsed by the author of Mana and Artifice.

## Requirements

- Minecraft 1.20.1 with Forge or NeoForge, version 47.1.99 or later. Tested on Forge 47.4.28; not yet tested on NeoForge with MnA 4.0.x.
- Mana and Artifice **4.0.1 or later**. Tested with 4.0.1 and 4.0.2. The mixins target MnA's own code, so a later MnA version can break one of them; the game then stops with a Mixin error that names `mnapfixes`. For MnA 4.0.0, use the addon's version 2.0.0 (commit `e15043f`); for MnA 3.1.11, use 1.0.x (branch `core`).
- Install it on the server and on every client. The search fixes run on the server; the compass needle and particle fixes run on the client.

## Summary

| Area | MnA on its own | With the addon |
|---|---|---|
| Server stops during a search | A Ritual of Locating's reagents can be lost. In single-player, the compass can say "still searching" until the game is restarted | The search ends as "nothing found": the reagents drop at the ritual, and the compass can search again |
| Player leaves during a search | The search runs to its end, which takes minutes if the target can't generate. A player who comes back sooner has to wait for it | The search stops when the player leaves |
| Compass moved during a search | The result is lost without a message | The result goes to the compass where it is now |
| "New Generation Only" (structures) | Returns each structure once, so each use points farther away | Finds the nearest structure nobody has been near, the same one every time |
| "New Generation Only" (biomes) | Biome compasses have no modes | New: a mode toggle for Biome compasses |
| Compass target | A structure is tracked at its start chunk's corner, at Y 0 | The real centre and height are recorded too; MnA's needle points at the centre |
| Compass use | A right-click aimed at a block does nothing | The click searches or toggles the mode |
| Ritual of Locating | The ritual ends at once and nothing shows that its search is still running, which can take minutes | Particles and sounds at the ritual's centre while it searches and when it ends |
| Curios | MnA curios work in their named slots | They work in Curios' generic slot too |
| Startup | A race in spell-adjuster registration can crash the game while loading | Registration is made thread-safe |
| Single-player and LAN hosts | A particle handler changes one shared map from two threads | Only the client thread uses it |

## Search fixes

Since 4.0.1, MnA searches on its own threads (`WorldUtils.locateStructureAsync` and `locateBiomeAsync`), so searching no longer freezes the server. The addon leaves the searching to MnA and fixes what happens around it. The one search it still runs itself is the Biome compass's "New Generation Only", a mode MnA doesn't have.

MagiChem's Traveller's Compass is a Thaumaturgic Compass underneath, so it gets every compass fix too.

### Searches that are cut short

MnA returns a `CompletableFuture<BlockPos>` for each search and keeps no list of the ones still running. Nothing ends a search early except a server stop, and then its result may never be delivered:

- **Ritual of Locating.** The ritual completes and uses up its reagents as soon as the search starts. If the server stops before the search ends, the player can end up with neither the compass nor the reagents.
- **Compass, single-player.** `ThaumaturgicCompass.SEARCHING` is static, so a player whose search never reported back stays in it after they leave the world. Every later use answers "The compass is still searching..." until the game is restarted.
- **Compass, any server.** When a player leaves, their search goes on. For a target that can't generate, that is every candidate in 100 rings, on up to four threads, plus chunks loaded for nobody. If the player comes back before it ends, their compass is blocked until then.

The addon remembers each unfinished search and completes its future with `null`, MnA's own "nothing found", when the player leaves or the server stops. MnA's callbacks then tidy up by themselves: the compass is free again, and the ritual drops its reagents. On a server stop this happens before the worlds are saved, so the reagents are saved with them. A ritual goes on without its caster, as MnA designed it. (`search/MnaSearches`; patches `WorldUtils` and `ThaumaturgicCompass.search_structure` and `search_biome`.)

Completing the future doesn't stop the work behind it, so the addon also makes MnA's structure search stop once its future is done (patches `WorldUtils$StructureSearch`). In a test, MnA's search threads kept using about 16 seconds of CPU time every 5 seconds after the player had left; with the addon they were idle within 5 seconds.

### A compass that moves during its search

MnA writes the result to the `ItemStack` object from the click. Picking the compass up with the mouse, shift-clicking it, or dropping it and picking it up again makes a new object and empties the old one, so MnA drops the result without a message. The addon looks for the compass in the player's inventory and on the cursor and hands MnA the object that is there now (patches `ThaumaturgicCompass.finishSearch`).

If the player changed the compass's mode during the search, the result no longer fits and is dropped; the next use searches in the new mode.

### "New Generation Only" for structures

MnA's mode uses vanilla's claims: `StructureStart.canBeReferenced` skips a structure that an earlier search returned, and `StructureManager.addReference` claims the one it returns. Explorer maps share these claims. So each use points farther away, and nothing checks whether anyone has actually been there: in tests, MnA skipped a village nobody had visited because an earlier search had returned it, and returned one that already had a generated chunk.

With the addon, "New Generation Only" returns the nearest structure **none of whose chunks has ever been fully generated**. A chunk becomes fully generated only when a player comes near it, or when something loads it for real. Locating a structure, or generating its neighbours, leaves only partly generated chunks. So no fully generated chunk under a structure means nobody has been there. Nothing is claimed, and repeated searches return the same structure until someone visits it.

The rest of the search is MnA's, so this works for every structure MnA can find, strongholds included. (`search/FootprintCheck`; patches `WorldUtils$StructureSearch.verify`.)

### "New Generation Only" for biomes (new)

MnA's Biome compass has no mode. The addon adds one:

- A plain use on a Biome compass toggles "New Generation Only", with MnA's own "Mode Changed" message. The tooltip shows MnA's existing hint, "Use to change Mode. Sneak + Use to re-search."
- In this mode a match counts only if its biome patch is unexplored. The patch is the connected area of chunks that hold the biome at the matched height. If any fully generated chunk of the patch lies within 16 chunks of the match (configurable), the match is skipped.
- Rituals are unchanged.
- The whole feature can be switched off in the config, which also restores MnA's tooltip.

Only the server thread may ask whether a chunk has been generated, so this search can't run on MnA's threads. It runs a step at a time at the end of each server tick, 10 ms of work per step by default (`search/SearchScheduler`). It looks at the same columns as MnA's own search, in the same order (`search/BiomeSearchJob`). MnA waits for it as for its own search (patches `ThaumaturgicCompass.search_biome`), so a player still has one search at a time and gets MnA's usual messages.

This covers vanilla's two biome sources: the multi-noise one (Overworld and Nether, TerraBlender's regions included) and the End's. In a dimension with any other biome source, the compass does MnA's normal search, and the log says so.

### The true target position

MnA tracks a found structure at its locate point: the corner of the structure's start chunk, at Y 0. With the addon, each result also records where the structure really is: the centre of the box around all its pieces, with a height labelled `exact`, `approximate` or `unknown`. For a biome, the record is the point the search returned.

- The record sits inside the compass's `LodestonePos` as `mnapfixes_target`. MnA's own X, Y and Z there are unchanged, so anything that reads them gets what it got before.
- It is written for every result, from the compass and from the Ritual of Locating (patches `ThaumaturgicCompass.setTrackedPosition`).
- MnA's own compass needle points at the true X and Z whenever the compass has a valid target. This changes only the client-side needle; `getTrackedPosition` is untouched.
- Other mods can read the record. MagiChem's Traveller's Compass does since 0.5.3. See [Reading the true target](#reading-the-true-target).

### Ritual of Locating: something to see

Since MnA 4.0.1, the ritual is over as soon as its search starts, and the compass or the reagents turn up later. For a target that can't generate, "later" was more than three minutes in testing, with nothing to see at the ritual.

The addon shows a ring of particles and a chime when the search starts. For a structure, the ring widens and the chime rises as the search moves outward. A find draws a line of particles toward the target; a miss gives a puff of smoke. MnA's own search triggers all of this, so nothing extra runs every tick. The visuals are placeholders, all in one class (`visual/RitualVisuals`) so an artist can replace them. (Patches `RitualEffectLocate.applyRitualEffect` and `WorldUtils$StructureSearch.scanRings`.)

## Other fixes

### Right-clicks aimed at a block

`ThaumaturgicCompass.useOn` returns `SUCCESS` without doing anything, so `use` never runs: no search and no mode toggle while looking at a block. The addon returns `PASS`, so the click goes on to `use`. The compass still can't be bound to a lodestone, as before.

### MnA curios in Curios' generic slot

MnA checks for a curio only in its named slot (ring, necklace, ...) through `CuriosInterop.IsItemInCurioSlot`. Curios lets anything that fits a named slot go in the generic "curio" slot too, and MnA's own data gives players that slot, but MnA doesn't count a curio worn there. For example:
- the Ring of the Skies loses its faster Fling and its protection from wall impacts;
- the Amulet of the Battlemage loses its melee bonus and free upkeep for bound weapons;
- the Warding Amulet loses free upkeep for Bound Shield;
- the Bonefeather, Reedfeather and Coalfeather charms lose their death save.

In MnA 4.0.1, a copy in the generic slot can also hide a second copy in the named slot. MnA 4.0.2 fixes that.

The addon also accepts a curio found in the generic slot. It can only turn MnA's "not equipped" into "equipped", never the reverse. Keybinds that MnA ties to a named slot are left as MnA built them.

A charm that saves its wearer from the generic slot is used up, as it is in its named slot. Since 4.0.2, MnA looks for the curio to use up only in the named slot, so there the addon also patches `CuriosInterop.FindInCurioSlot`.

### Startup crash in spell-adjuster registration

`SpellCaster.registerAdjuster` adds to a plain list with no lock. Forge loads mods in parallel, so two mods registering adjusters at the same time can lose adjusters, or crash the game during loading with `ArrayIndexOutOfBoundsException` inside `SpellCaster.registerAdjuster`. This was seen with MnA Attributes in a large pack, and once on a small MnA 4.0.1 test server with MagiChem and without the addon. The addon holds a lock around the add. A stress test lost most adds without the lock and none with it.

### A particle handler that runs on two threads

`EffectParticleSpawner.onLivingTick` keeps a static `WeakHashMap` of which entities were on the ground. In single-player, and for the host of a LAN game, the handler runs for the client's entities and for the integrated server's, on two threads. A `WeakHashMap` isn't safe for that and could, in the worst case, hang the game. This was found by reading the code; no hang has been seen. The handler has nothing to do on the server side, so the addon makes it return there at once.

## Fixed in MnA itself

Earlier versions of the addon also fixed these. MnA now fixes them itself, so this version leaves them to MnA.

In MnA 4.0.1:
- **The server freeze.** The Ritual of Locating and the compass used to search inside one server tick, which could hold the server for minutes and make a dedicated server's watchdog stop it. MnA now searches on its own threads. The addon's structure search and its paced ritual are gone.
- **The compass's mode** was reset by every result.
- **A Biome compass** could re-search only once.

In MnA 4.0.0:
- **"Requires Tier X" tooltips** could show the wrong tier, and a different one each launch.
- **The construct task editor:** recenter could push the nodes off the panel, and a green tether preview didn't always connect.
- **Rejoining a world** could disconnect the player when an MnA message arrived before the client world existed.

## Configuration

Each world has its own settings file, `<world>/serverconfig/mnapfixes-server.toml`, created on first load. Clients receive the settings when they log in. To ship defaults for new worlds in a pack, put a complete copy in `defaultconfigs/mnapfixes-server.toml`.

| Key | Default | Range | What it does |
|---|---|---|---|
| `search.tickBudgetMs` | 10 | 1–40 | How long a Biome compass's "New Generation Only" search may work in one server tick, in milliseconds |
| `search.searchesPerTick` | 2 | 0–64 | How many of these searches step each tick; the rest wait their turn. 0: no limit |
| `biomeNewMode.enabled` | true | | The Biome compass "New Generation Only" mode |
| `biomeNewMode.radiusChunks` | 16 | 1–16 | How far that mode looks for explored chunks of the same biome patch |
| `debug.commands` | false | | The `/mnapfixes` developer commands |

A file from an earlier version still has `search.structureGiveUpSteps` and `search.unpacedCapMs`. Forge removes them the first time the world loads, with a warning in the log for each, and keeps your other values.

The settings also apply while the world runs, but Forge's file watcher can miss a save, and a missed edit is overwritten when the world closes. Edit the file with the world or server stopped, or look for the `config: reloaded` line in the log after saving. On a dedicated server, tooltips and command completion follow a change at each player's next login.

## For modpack authors

- **Structures that can't generate.** If your pack replaces vanilla structures with other mods' versions (YUNG's temples, for example), a search for the vanilla one checks every candidate in MnA's 100 rings before it reports a miss. For the vanilla desert pyramid that took 3 to 3.5 minutes on a 32-thread PC, at a steady 20 TPS. Other players' searches share MnA's search threads with it meanwhile. To end these searches at once, give the vanilla structure an empty biome list (`"biomes": []` in a datapack override of its structure JSON). Don't empty the `#minecraft:has_structure/*` biome tags instead: other mods' structures use them.
- **Wandering Wizard.** Since 4.0.1, MnA has its own structure tag, `mna:no_thaum_link`. The wizard doesn't offer Thaumaturgic Links for structures in it, so it's a good place for the structures your pack replaces.
- **Log lines.** The addon logs a line when it ends, redirects or drops an MnA search (`MnA search:`), when it writes a target (`compass target:`), and for each biome "New Generation Only" search with its result and cost (`biome search:`).

## For developers

### Reading the true target

The record sits inside the compass's `LodestonePos`, next to MnA's own point:

```
LodestonePos: {
  X: int, Y: int, Z: int,        // MnA's point, unchanged
  mnapfixes_target: {
    X: int,
    Y: int,                      // absent when YQuality is "unknown"
    Z: int,
    YQuality: "exact" | "approximate" | "unknown",
    Source: "structure_start" | "biome"
  }
}
LodestoneDimension               // unchanged; the target is in this dimension
```

**X and Z.** For a structure, the centre of the box around all its pieces. For a biome, the point the search returned, which is also MnA's own X and Z.

**YQuality:**

| Value | When | How far to trust Y |
|---|---|---|
| `exact` | The structure's pieces already have their final height. That covers jigsaw structures (villages and most modded ones); desert pyramids, jungle temples, swamp huts, shipwrecks, ocean ruins and buried treasure once their chunk has generated; and the types built at a fixed height: stronghold, fortress, mineshaft, monument, mansion, end city, ruined portal and nether fossil | Y is the centre of the real box. It can be underground: a stronghold's centre came out at Y −25 in testing |
| `approximate` | A structure whose chunk hasn't generated yet (its height is estimated with vanilla's own placement rule on the world generator's terrain heights), every igloo, structure types the addon hasn't classified yet, and every biome | In tests a shipwreck and an ocean ruin came out exact to the block, and buried treasure 4 blocks too high. An igloo's box includes its basement, so its centre can be about 12 blocks below the entrance |
| `unknown` | The height couldn't be worked out | There is no `Y` key; use X and Z only |

**A biome's Y.** The biome search samples the searcher's own height first, then steps of 64. So the Y is usually the height the player or the ritual searched from, not the surface.

**Source.** `structure_start` is read from the structure start the world generator built; `biome` comes from a biome search.

**Other values.** If `YQuality` or `Source` holds anything not listed here, treat the whole target as absent. Later versions may add values.

**When it is there.**
- It is written in the same server call as MnA's `ThaumaturgicCompass.setTrackedPosition`, right after it.
- Every new result replaces `LodestonePos`, and any old target goes with it. When no target could be worked out, the new `LodestonePos` has none. So a target always belongs to the point next to it.
- It is ordinary item NBT: it survives a save and reload, and it moves with `LodestonePos` when another mod copies that compound whole.

**Reading it without depending on the addon:**

```java
CompoundTag tag = stack.getTag();
if (tag != null && tag.contains("LodestonePos", Tag.TAG_COMPOUND)) {
    CompoundTag lodestone = tag.getCompound("LodestonePos");
    if (lodestone.contains("mnapfixes_target", Tag.TAG_COMPOUND)) {
        CompoundTag target = lodestone.getCompound("mnapfixes_target");
        String yQuality = target.getString("YQuality");   // "exact", "approximate" or "unknown"
        int x = target.getInt("X");
        int z = target.getInt("Z");
        boolean hasY = target.contains("Y", Tag.TAG_INT);
        // ...
    }
}
```

**Reading it with the addon on your compile classpath:** `com.terantic.mnapfixes.api.CompassTargets.get(stack)` returns an `Optional<CompassTarget>`. `CompassTarget` is a record `(BlockPos pos, YQuality yQuality, Source source)`; with `UNKNOWN`, the position's Y is 0. `get` returns empty for anything incomplete or unrecognised.

**Using it for a needle or a distance.** To agree with MnA's needle while the addon is installed:
- Point at the target's X and Z when the compass has a valid target, otherwise at MnA's point. The point counts only when `LodestoneDimension` is present and is the player's current dimension; otherwise the needle spins, as MnA's always has.
- For a distance: 3D to a structure target with a Y (`exact` or `approximate`); horizontal to X and Z for a biome target or an `unknown` one; and with no target, horizontal to MnA's X and Z. MnA's own Y for a structure is always 0, so a 3D distance to it is off by the player's height near the target.

### The delivery event

`CompassTargetDeliveredEvent` is posted on `MinecraftForge.EVENT_BUS`, on the server thread, right after a compass search has written its result and target:

```java
com.terantic.mnapfixes.api.CompassTargetDeliveredEvent
    getPlayer()  // ServerPlayer
    getStack()   // the compass stack that got the result
    getKey()     // the tracked structure or biome ID
    getTarget()  // MnA's point, the same as LodestonePos X/Y/Z
```

- It is posted for every compass search that finds something. Since MnA 4.0.1, these results arrive after the compass's `use` has returned, so a mod that copies compass NBT at the end of `use` won't see them there.
- It isn't posted for a miss, or for a Ritual of Locating, whose result is a new compass that nobody holds yet.
- To keep the addon an optional dependency, register the listener only when `ModList.get().isLoaded("mnapfixes")`, and reference the event class only from that listener class.

### Developer commands

With `debug.commands = true`, operators get `/mnapfixes`:
- `target`: MnA's point and the true target of the compass in your hand;
- `biomenew` and `biomenewparity`: check the biome "New Generation Only" search;
- `adjusters` and `adjusterrace`: check the spell-adjuster fix.

`biomenew` and `biomenewparity` can freeze the server for up to a minute, so leave the commands off on a live server.

### Building

Java 17. `gradlew build` writes `build/libs/mnapfixes-<version>.jar`. MnA's jar and the other dependencies aren't in this repository; `build.gradle` lists what it expects in `libs/`.

### Where things are

- `mixin/`: every patch to MnA or vanilla, each with a comment saying what it changes and why.
- `search/`: the clean-up of MnA's searches, the "New Generation Only" tests, the true target, and the biome search with its scheduler.
- `api/`: what other mods can use.
- `config/`, `visual/`, `debug/`: the settings, the ritual visuals and the developer commands.

## Known limits

- A crash during a Ritual of Locating's search still loses its reagents. The clean-up runs when the server stops normally.
- A compass that is on the ground or in a container when its result arrives doesn't get it, and there is no message. Search again.
- In biome "New Generation Only", a rare biome near explored land can turn a quick find into a search of MnA's whole 6,400-block range. That took about 50 seconds in testing.
- The ritual's visuals are placeholders. During a biome search only the first ring shows; these searches took at most a few seconds in testing.

## License

The addon is released under the [MIT License](LICENSE).

Mana and Artifice itself is All Rights Reserved, and the MIT License doesn't extend to it. This repository contains none of its code or assets, and the addon patches it only at runtime.
