# MnA Proposed Fixes

An unofficial Forge addon for **Mana and Artifice 3.1.11** (Minecraft 1.20.1). It stops the Ritual of Locating and the Thaumaturgic Compass from freezing or crashing the server, makes the compass's "New Generation Only" mode find what its name says, records where a found structure really is, and fixes several smaller MnA bugs.

The addon changes MnA only through Mixins, at runtime. This repository contains no MnA code or assets. It is meant both as a stopgap for players and packs and as a worked example for MnA's developer: each fix below says what goes wrong in MnA and which MnA code the addon patches.

Not affiliated with or endorsed by the author of Mana and Artifice.

## Requirements

- Minecraft 1.20.1 with Forge or NeoForge, version 47.1.99 or later. Tested on Forge 47.4.28 and NeoForge 47.1.99.
- Mana and Artifice **exactly 3.1.11**. The mixins target that version's code, so Forge refuses to load the addon with any other version.
- Install it on the server and on every client. The search fixes run on the server; the tooltip, compass needle, construct task editor and rejoin fixes run on the client.

## Summary

| Area | Problem in MnA 3.1.11 | With the addon |
|---|---|---|
| Ritual of Locating | The whole search runs inside one server tick; a target that can't generate can hold the server for minutes, and a dedicated server's watchdog kills it after 60 s | The ritual waits while the search runs a little each tick, then MnA finishes it as usual |
| Thaumaturgic Compass | Same search, same freeze, on every sneak-use | The search runs in the background; the result arrives when it's done |
| Other callers of MnA's locate | Same freeze | The same search engine, capped at 5 s |
| Search speed | Vanilla's locate, checked candidate by candidate | Same answers as vanilla, far less work |
| "New Generation Only" (structures) | Skips structures an earlier search returned; each use points farther away, and nothing checks whether anyone has been there | Finds the nearest structure nobody has been near, the same one every time |
| "New Generation Only" (biomes) | Biome compasses have no modes | New: a mode toggle for Biome compasses |
| Compass target | A structure is tracked at its start chunk's corner, at Y 0 | The real centre and height are recorded too; MnA's needle points at the centre |
| Compass mode | Every result resets the mode | The mode is kept |
| Biome compass | Can re-search only once | Re-searches work every time |
| Compass use | A right-click aimed at a block does nothing | The click searches or toggles as it should |
| "Requires Tier X" tooltips | Can show the wrong tier, and a different one each launch | Shows the tier from MnA's own recipes |
| Curios | MnA curios in Curios' generic slot lose their effects | They work in the generic slot too |
| Construct task editor | Recenter can push the nodes off the panel; a green tether preview doesn't always connect | Recenter centres the nodes; green means it connects |
| Startup | A race in spell-adjuster registration can crash the game while loading | Registration is made thread-safe |
| Rejoining a world | Some packs disconnect the player on rejoin | MnA's early login message waits for the world |

## Search fixes

### Why MnA's searches freeze the server

The Ritual of Locating and the Thaumaturgic Compass both go through `WorldUtils.locateStructure`, which calls vanilla's `ChunkGenerator.findNearestMapStructure` with a radius of 100 on the server thread, and `WorldUtils.locateBiome`, which calls `ServerLevel.findClosestBiome3d` with a radius of 6,400 blocks. Neither returns until it has an answer.

When the target can't generate, the structure search checks every candidate position in all 100 rings: 201 × 201 = 40,401 of them. A common case: a link to the vanilla desert pyramid while YUNG's Better Desert Temples replaces it. YUNG's stops the structure from being built, but the vanilla structure set stays registered, so locate keeps finding candidates and never a structure. Each candidate needs terrain heights before its biome is even checked. On a Terralith world, one such Ritual of Locating measured **700 s (about 12 minutes) of server-thread work**. On a dedicated server, Minecraft's watchdog stops the server after 60 s. Biome searches have the same shape: a biome absent from the search area held the Overworld's server thread for 118.7 s.

MnA's `catch (Throwable)` around the call can't help: the problem is the time, not an exception.

### The search engine

The addon has its own structure search (`search/SearchJob`) that gives vanilla's answer in far less work:

- It visits candidates in exactly vanilla's ring order and reaches vanilla's verdict on each, so it returns the same structure vanilla's locate would. This was checked side by side against vanilla's locate, in a dev world and in a full modpack: villages, pillager outposts, YUNG's desert temples, igloos, Nether fortresses and others.
- Cheap tests come first. One is the placement's own rule (frequency and exclusion zones), which vanilla's world generator applies before building a structure but vanilla's locate never asks. Another is a single biome sample at the top of the world, used only where it provably can't reject a position vanilla would accept. That holds for Terralith-style biome layouts, but not for vanilla's own, where the test switches itself off. Both tests are used only in regions with no saved chunks: saved data may come from older world generation, and vanilla reads it first, so candidates in saved regions go straight to vanilla's check.
- Whatever these tests can't settle goes to vanilla's own per-candidate check.
- Structures the engine doesn't handle stay with vanilla, unchanged: anything that isn't a single random-spread placement, such as vanilla strongholds, and structure sets with several placements.

The blocked desert-pyramid search that held the server for 700 s now takes a few seconds of work, spread over about 25 seconds of play at a steady 20 TPS.

### Paced searches

Paced searches run a step at a time at the end of each server tick, 10 ms of work per step by default (`search/SearchScheduler`). The server keeps ticking normally while they run.

**Ritual of Locating** (patches `Ritual.logic_processRitual`):
- The ritual waits in its processing stage while its search runs, then hands the answer to MnA's own ritual code, which finishes exactly as before: a compass on success, MnA's failure (reagents dropped) on a miss.
- A structure search gives up after 2,400 steps (at least 2 minutes) and ends in MnA's normal failure. Biome searches have no step limit; the edge of the search area ends them.
- Progress is saved with the ritual, so a search carries on after a save and reload or a chunk unload.
- While it waits, the ritual shows placeholder visuals: a ring of particles that widens as the search goes out, and a chime. A find draws a line of particles toward the target; a miss gives a puff of smoke. These are all in one class (`visual/RitualVisuals`) so an artist can replace them.

**Thaumaturgic Compass** (patches `ThaumaturgicCompass.search_structure` and `search_biome`):
- A sneak-use starts a background search, with MnA's usual "Re-searching..." message. The result is written to the compass when the search ends, through MnA's own success and miss messages.
- Each player has one search at a time. A new search replaces the old one, and clicking again for the same search is ignored.
- A result that no longer fits its compass (a different target or mode by then, or a different compass) is dropped. Logging out cancels the search.
- Structure searches give up after 2,400 steps, with MnA's miss message.
- MagiChem's Traveller's Compass is a Thaumaturgic Compass underneath, so it gets all of this too.

**Taking turns.** By default two paced searches step per tick, rituals included; the rest wait their turn. This bounds the work per tick however many players search at once. Results don't change, only how long a search takes.

**Other callers.** Any other call into MnA's locate, for example from another mod, can't wait for a paced answer. It runs on the engine in one go, capped at 5 seconds, and ends as not found at the cap (patches `WorldUtils.locateStructure`).

**Biome searches** run vanilla's own spiral, in steps, for the same answer as vanilla. This covers vanilla's two biome sources: the multi-noise one (Overworld and Nether) and the End's. Dimensions with any other biome source keep MnA's own search.

### "New Generation Only" for structures

MnA's mode passes `skipKnown = true` to vanilla's locate. That skips structures an earlier search already claimed (a claim shared with explorer maps): each use claims the structure it returns, so the next use points farther away, and it never checks whether anyone has actually been there.

With the addon, "New Generation Only" returns the nearest structure **none of whose chunks has ever been fully generated**. A chunk becomes fully generated only when a player comes near it, or when something loads it for real. Locating a structure, or generating its neighbours, leaves only partly generated chunks. So no fully generated chunk under a structure means nobody has been there. Nothing is claimed, and repeated searches return the same structure until someone visits it.

Searches the engine doesn't handle keep MnA's behaviour, and the log says so.

### "New Generation Only" for biomes (new)

MnA's Biome compass has no mode. The addon adds one:
- A plain use on a Biome compass toggles "New Generation Only", with MnA's own "Mode Changed" message. The tooltip shows MnA's existing hint, "Use to change Mode. Sneak + Use to re-search."
- In this mode a match counts only if its biome patch is unexplored. The patch is the connected area of chunks that hold the biome at the matched height. If any fully generated chunk of the patch lies within 16 chunks of the match (configurable), the match is skipped.
- Rituals are unchanged.
- The whole feature can be switched off in the config, which also restores MnA's tooltip.

### The true target position

MnA tracks a found structure at its locate point: the corner of the structure's start chunk, at Y 0. With the addon, each result also records where the structure really is: the centre of the box around all its pieces, with a height labelled `exact`, `approximate` or `unknown`. For a biome, the record is the point the search matched.

- The record sits inside the compass's `LodestonePos` as `mnapfixes_target`. MnA's own X, Y and Z there are unchanged, so anything that reads them gets what it got before.
- It is written for every way a compass gets a result: the paced search, MnA's own compass search, and the Ritual of Locating's new compass.
- MnA's own compass needle now points at the true X and Z whenever the compass has a valid target. This changes only the client-side needle; `getTrackedPosition` is untouched.
- Other mods can read the record. MagiChem's Traveller's Compass is the first intended reader. See [Reading the true target](#reading-the-true-target).

## Compass fixes

The three fixes below match the workarounds MagiChem's Traveller's Compass already carries; with the addon, the base compass behaves the same way. All three are in `mixin/ThaumaturgicCompassMixin`.

- **Every result reset the mode.** `ThaumaturgicCompass.setTrackedPosition` writes `tracking_mode = false`, so every ritual result and every re-search silently switched the compass back to "New Generation and Existing Chunks". The addon skips that one write.
- **A Biome compass could re-search only once.** `search_biome` saves its result as `TrackType.Structure`, so the next re-search runs the structure search with a biome ID and fails at once. The addon saves it as `TrackType.Biome`.
- **Right-clicks aimed at a block did nothing.** `useOn` returns `SUCCESS` without doing anything, so `use` never runs: no search and no mode toggle while looking at a block. The addon returns `PASS`, so the click goes on to `use`. The compass still can't be bound to a lodestone, as before.

## Other fixes

### "Requires Tier X" tooltips

MnA takes an item's tier from the first of its recipes after sorting them. But the comparator treats a recipe of any other type as equal to every tier, and the recipe list comes in a different order each launch. So the tier shown can be wrong, and can change from launch to launch. This is common with MagiChem, which adds many recipes for MnA items: for example, the Gold Smart Head showed Tier 5 instead of 3. MagiChem warns about it in chat when a player joins.

The addon shows the lowest tier among MnA's own recipes for the item (patches `ClientEventHandler.onTooltipRender`; the rule is in `tier/TierRules`). Only the tooltip changes; no gameplay reads this value.

### MnA curios in Curios' generic slot

MnA checks for a curio only in its named slot (ring, necklace, ...) through `CuriosInterop.IsItemInCurioSlot`. Curios lets anything that fits a named slot go in the generic "curio" slot too, but MnA didn't count it there. For example:
- the Ring of the Skies lost its faster Fling and its protection from wall impacts;
- the Amulet of the Battlemage lost its melee bonus and free upkeep for bound weapons;
- the Warding Amulet lost free upkeep for Bound Shield;
- the Bonefeather, Reedfeather and Coalfeather charms lost their death save.

A copy in the generic slot could also hide a second copy in the named slot.

The addon also accepts a curio found in the generic slot. It can only turn MnA's "not equipped" into "equipped", never the reverse. Keybinds that MnA ties to a named slot are left as MnA built them.

### Construct task editor

Two fixes in MnA's task editor for constructs (`GuiLodestarV2`):
- **Recenter.** Recentering, which also runs each time the screen opens or resizes, moved the graph to a fixed point that ignores where the panel sits on the screen. At larger window sizes the nodes landed off the panel, and you had to zoom out and pan to find them. The addon centres the nodes and groups on the panel at any window size.
- **Tether preview.** The preview colour used the raw mouse position, but the drop uses the zoom-scaled one. So away from zoom 1, a green preview didn't always connect. The addon makes the preview use the same position as the drop, so green means it will connect.

### Startup crash in spell-adjuster registration

`SpellCaster.registerAdjuster` adds to a plain list with no lock. Forge loads mods in parallel, so two mods registering adjusters at the same time can lose adjusters, or crash the game during loading with `ArrayIndexOutOfBoundsException` inside `SpellCaster.registerAdjuster`. This was seen with MnA Attributes in a large pack. The addon holds a lock around the add. A stress test lost most adds without the lock and none with it.

### Disconnect when rejoining a world

MnA handles some of its network messages on the network thread and looks up the client world there. One such message, `RecalculateGuidebookUnlocks`, is sent during login. If it arrives before the client world exists, Forge's lookup throws and the connection drops, with "Connection Lost / Internal Exception: java.lang.NullPointerException". In a large pack, rejoining an affected world within the same game session disconnected the player every time, with or without this addon. The addon queues such a message for the main thread, which runs it once the login has built the world (patches `ClientMessageHandler`).

## Configuration

Each world has its own settings file, `<world>/serverconfig/mnapfixes-server.toml`, created on first load. Clients receive the settings when they log in. To ship defaults for new worlds in a pack, put a complete copy in `defaultconfigs/mnapfixes-server.toml`.

| Key | Default | Range | What it does |
|---|---|---|---|
| `search.tickBudgetMs` | 10 | 1–40 | Work per paced search per server tick, in milliseconds |
| `search.structureGiveUpSteps` | 2400 | 200–36000 | Steps a compass or ritual structure search may take before it gives up (at least 2 minutes at the default) |
| `search.unpacedCapMs` | 5000 | 100–30000 | The longest a search that must answer at once may run, such as one from another mod. Keep it well under `max-tick-time` |
| `search.searchesPerTick` | 2 | 0–64 | How many paced searches step each tick; the rest wait their turn. 0: no limit |
| `biomeNewMode.enabled` | true | | The Biome compass "New Generation Only" mode |
| `biomeNewMode.radiusChunks` | 16 | 1–16 | How far that mode looks for explored chunks of the same biome patch |
| `debug.commands` | false | | The `/mnapfixes` developer commands |

The settings also apply while the world runs, but Forge's file watcher can miss a save, and a missed edit is overwritten when the world closes. Edit the file with the world or server stopped, or look for the `config: reloaded` line in the log after saving. On a dedicated server, tooltips and command completion follow a change at each player's next login.

## For modpack authors

- The addon makes searches for targets that can't generate harmless, but they still cost a little work each time. If your pack replaces vanilla structures with other mods' versions (YUNG's temples, for example), you can also give the vanilla structures an empty biome list (`"biomes": []` in a datapack override of their structure JSON). Then they have no placements, and locate returns at once. Don't empty the `#minecraft:has_structure/*` biome tags instead: other mods' structures use them.
- The addon logs one line for each search it routes or finishes (`compass search:`, `ritual search:`, `locate route:` and similar), with its result and cost.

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

**X and Z.** For a structure, the centre of the box around all its pieces. For a biome, the point MnA's search matched, which is also MnA's own X and Z.

**YQuality:**

| Value | When | How far to trust Y |
|---|---|---|
| `exact` | The structure's pieces already have their final height. That covers jigsaw structures (villages and most modded ones); desert pyramids, jungle temples, swamp huts, shipwrecks, ocean ruins and buried treasure once their chunk has generated; and the types built at a fixed height: stronghold, fortress, mineshaft, monument, mansion, end city, ruined portal and nether fossil | Y is the centre of the real box. It can be underground: a stronghold's centre came out at Y −25 in testing |
| `approximate` | A structure whose chunk hasn't generated yet (its height is estimated with vanilla's own placement rule on the world generator's terrain heights), every igloo, structure types the addon hasn't classified yet, and every biome | In tests a shipwreck and an ocean ruin came out exact to the block, and buried treasure 4 blocks too high. An igloo's box includes its basement, so its centre can be about 12 blocks below the entrance |
| `unknown` | The height couldn't be worked out | There is no `Y` key; use X and Z only |

**A biome's Y.** MnA's biome search samples the searcher's own height first, then steps of 64. So the Y is usually the height the player or the ritual searched from, not the surface.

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

`CompassTargetDeliveredEvent` is posted on `MinecraftForge.EVENT_BUS`, on the server thread, right after a paced compass search writes its result and target:

```java
com.terantic.mnapfixes.api.CompassTargetDeliveredEvent
    getPlayer()  // ServerPlayer
    getStack()   // the compass stack that got the result
    getKey()     // the tracked structure or biome ID
    getTarget()  // MnA's point, the same as LodestonePos X/Y/Z
```

- It is posted only for the addon's paced searches. Those results arrive after the compass's `use` has returned, so a mod that copies compass NBT at the end of `use` won't see them there. MnA's own search writes its result inside `use`, and the ritual's result is on a new compass.
- To keep the addon an optional dependency, register the listener only when `ModList.get().isLoaded("mnapfixes")`, and reference the event class only from that listener class.

### Developer commands

With `debug.commands = true`, operators get `/mnapfixes`:
- for structures: `bench`, `ringtest`, `search`, `searchpaced`, `parity`, `skipknown`, `newsearch` and `locate`;
- for biomes: `biomeparity`, `biomenew` and `biomenewparity`;
- for the true target: `target`;
- for the other fixes: `adjusters`, `adjusterrace` and `tiers`.

They measure the engine and compare it with vanilla. Some run unpaced and can freeze the server for a while, and some change the world (`skipknown` claims structures), so leave them off on a live server.

### Building

Java 17. `gradlew build` writes `build/libs/mnapfixes-<version>.jar`.

### Where things are

- `mixin/`: every patch to MnA or vanilla, each with a comment saying what it changes and why.
- `search/`: the search engine, the scheduler, and the "New Generation Only" tests.
- `api/`: what other mods can use.
- `config/`, `tier/`, `visual/`: the settings, the tooltip rule and the ritual visuals.

## Known limits

- Structures the engine doesn't handle, such as vanilla strongholds, run vanilla's search as before.
- Biome searches have no step limit. A biome that doesn't exist within MnA's 6,400-block range takes about ten minutes of background searching before the compass or ritual reports a miss. The server keeps running normally meanwhile.
- In biome "New Generation Only", a rare biome near explored land can turn a quick find into a search of the whole range.
- The ritual's visuals are placeholders.

## License

The addon is released under the [MIT License](LICENSE).

Mana and Artifice itself is All Rights Reserved, and the MIT License doesn't extend to it. This repository contains none of its code or assets, and the addon patches it only at runtime.
