package com.terantic.mnapfixes.search;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.mixin.ChunkMapAccessor;

import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureStart;

import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

// "New Generation Only" - a structure is new while no chunk under it has reached full status.
// A chunk reaches full status only when it's generated all the way, which happens when a player comes near (or
// something else loads it for real); locating a structure, and generating its neighbours, leave only partial
// chunks.  So no full chunk under it means nobody has been there.  MnA's own "New Generation Only" uses vanilla's
// claims instead (StructureStart.canBeReferenced), which only skip structures that an earlier search returned.
@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public final class FootprintCheck {

    // Vanilla only places pieces in chunks within 8 of the start chunk (the STRUCTURE_REFERENCES range).
    static final int REFERENCE_RANGE = 8;

    // How the disk spells "full": ChunkSerializer saves the status' registry key as text.
    static final String FULL_ON_DISK = "minecraft:full";

    // The answer for one structure; why says what decided it (for log and dev command).
    public record Verdict(boolean isNew, String why) {}

    // fullIn's answer for a failed disk read. One spelling for the two places that use it.
    static final String SCAN_FAILED = "scan failed";

    // One structure: the level and structure objects themselves, and the start chunk.
    private record Key(ServerLevel level, Structure structure, ChunkPos startChunk) {}

    // Structures found not new this session. "Not new" is permanent (a full chunk never goes back), so it
    // is kept until server stop; "new" and failed reads are never kept. Server thread only.
    private static final Set<Key> notNew = new HashSet<>();

    // Reads the start in startChunk and tests the chunks under it, stopping at the first full one.
    // Server thread only. No start counts as not new.
    public static Verdict test(ServerLevel level, Holder<Structure> structure, ChunkPos startChunk) {
        Key key = new Key(level, structure.value(), startChunk);
        if (notNew.contains(key)) {
            return new Verdict(false, "cached");
        }
        long begin = System.nanoTime();
        ChunkAccess access = level.getChunk(startChunk.x, startChunk.z, ChunkStatus.STRUCTURE_STARTS);
        StructureStart start = level.structureManager().getStartForStructure(
            SectionPos.bottomOf(access), structure.value(), access);
        if (start == null || !start.isValid()) {
            return new Verdict(false, "no start in chunk " + startChunk);
        }
        List<ChunkPos> chunks = footprint(StructureTargets.realBox(level, start), startChunk);
        for (int i = 0; i < chunks.size(); i++) {
            String source = fullIn(level, chunks.get(i));
            if (source != null) {
                if (!SCAN_FAILED.equals(source)) {
                    notNew.add(key);
                }
                MNapBase.LOGGER.debug("footprint check: {} in {} is not new, chunk {} is full ({})",
                    structure.unwrapKey().map(name -> name.location().toString()).orElse("?"), startChunk, chunks.get(i),
                    source);
                return new Verdict(false, "full (" + source + ") at #" + (i + 1) + " of " + chunks.size()
                    + " " + chunks.get(i) + ", " + (System.nanoTime() - begin) / 1_000 + " us");
            }
        }
        return new Verdict(true, "none of " + chunks.size() + " chunks full, "
            + (System.nanoTime() - begin) / 1_000 + " us");
    }

    // Every chunk under the box's X/Z, both corners included, clipped to the start chunk +/- 8.
    // Row by row: the first entry is the clipped low corner and the last is the clipped high corner.
    static List<ChunkPos> footprint(BoundingBox box, ChunkPos startChunk) {
        int minX = Math.max(SectionPos.blockToSectionCoord(box.minX()), startChunk.x - REFERENCE_RANGE);
        int maxX = Math.min(SectionPos.blockToSectionCoord(box.maxX()), startChunk.x + REFERENCE_RANGE);
        int minZ = Math.max(SectionPos.blockToSectionCoord(box.minZ()), startChunk.z - REFERENCE_RANGE);
        int maxZ = Math.min(SectionPos.blockToSectionCoord(box.maxZ()), startChunk.z + REFERENCE_RANGE);
        List<ChunkPos> chunks = new ArrayList<>();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                chunks.add(new ChunkPos(x, z));
            }
        }
        return chunks;
    }

    // Which source shows the chunk full: "now", "holder", or "disk", cheapest first; "scan failed" when the
    // disk read fails (counted as full).  Null when none does.  Loads nothing.
    static String fullIn(ServerLevel level, ChunkPos chunk) {
        if (level.getChunkSource().getChunkNow(chunk.x, chunk.z) != null) {
            return "now";
        }
        ChunkMapAccessor map = (ChunkMapAccessor) level.getChunkSource().chunkMap;
        ChunkHolder holder = map.mnapfixes$getVisibleChunkIfPresent(chunk.toLong());
        if (holder == null) {
            holder = map.mnapfixes$getPendingUnloads().get(chunk.toLong());
        }
        ChunkAccess held = holder == null ? null : holder.getLastAvailable();
        if (held != null && held.getStatus() == ChunkStatus.FULL) {
            return "holder";
        }
        CollectFields fields = new CollectFields(new FieldSelector(StringTag.TYPE, "Status"));
        try {
            level.getChunkSource().chunkMap.chunkScanner().scanChunk(chunk, fields).join();
        } catch (RuntimeException e) {
            MNapBase.LOGGER.warn("footprint check: scan failed for chunk {}, counted as full", chunk, e);
            return SCAN_FAILED;
        }
        if (fields.getResult() instanceof CompoundTag saved && FULL_ON_DISK.equals(saved.getString("Status"))) {
            return "disk";
        }
        return null;
    }

    // The set holds ServerLevel objects, and single-player reuses this static set in the next world.
    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (!notNew.isEmpty()) {
            MNapBase.LOGGER.info("FootprintCheck: cleared {} not-new verdict(s)", notNew.size());
            notNew.clear();
        }
    }
}
