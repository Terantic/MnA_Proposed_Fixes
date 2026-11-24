package com.terantic.mnapfixes.search;

import java.util.ArrayList;
import java.util.List;

import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.mixin.ChunkMapAccessor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.world.level.chunk.ImposterProtoChunk;

// Phase 8.1, log only: the chunks a found structure covers. 8.1d adds what state each one is in.
public class FootprintProbe {

    // Vanilla only places pieces in chunks within 8 of the start chunk (the STRUCTURE_REFERENCES range).
    private static final int REFERENCE_RANGE = 8;

    // How the disk spells "full": ChunkSerializer saves the status's registry key as text.
    private static final String FULL_ON_DISK = "minecraft:full";

    // One footprint chunk, read three ways (8.1). holderLevel is -1 when no holder exists;
    // diskStatus is null when the disk has no data for the chunk.
    private record ChunkState(ChunkPos chunk, boolean nowFull,
            int holderLevel, ChunkStatus holderStatus, long holderInhabited, boolean unloading,
            String diskStatus, long diskInhabited, boolean scanFailed, long scanMicros) {

        boolean existsAnywhere() {
            return nowFull || holderStatus != null || diskStatus != null || scanFailed;
        }

        String describe() {
            String holder = holderLevel < 0 ? "-"
                : (unloading ? "unloading, " : "") + "lvl " + holderLevel + " " + holderStatus + " inh " + holderInhabited;
            String disk = scanFailed ? "scan failed"
                : diskStatus == null ? "none"
                : diskStatus + " inh " + diskInhabited;
            return chunk + ": now " + (nowFull ? "full" : "-") + " | holder " + holder
                + " | disk " + disk + " (" + scanMicros + " us)";
        }

        // N1 (a): any source shows the chunk full.
        boolean fullAnywhere() {
            return nowFull || holderStatus == ChunkStatus.FULL || FULL_ON_DISK.equals(diskStatus);
        }

        // The test as first designed: getChunkNow, then the disk. Misses full chunks only the holder shows.
        boolean fullByNowOrDisk() {
            return nowFull || FULL_ON_DISK.equals(diskStatus);
        }

        // N1 (b), for the record: the larger of memory's and disk's inhabited time.
        long maxInhabited() {
            return Math.max(holderInhabited, diskInhabited);
        }

    }

    // Reads the start again (timed), works out its footprint and logs it.  Presence is null when vanilla ran
    // the search.  Never throws: it runs inside a delivery.
    public static boolean probe(ServerLevel level, Holder<Structure> structure, ChunkPos startChunk,
            StructureCheckResult presence) {
        try {
            long readStart = System.nanoTime();
            ChunkAccess access = level.getChunk(startChunk.x, startChunk.z, ChunkStatus.STRUCTURE_STARTS);
            StructureStart start = level.structureManager().getStartForStructure(
                SectionPos.bottomOf(access), structure.value(), access);
            long readMicros = (System.nanoTime() - readStart) / 1_000;
            if (start == null || !start.isValid()) {
                MNapBase.LOGGER.info("footprint: no start in chunk {}, read {} us", startChunk, readMicros);
                return false;
            }
            BoundingBox box = StructureTargets.realBox(level, start);
            ChunkPos boxMin = new ChunkPos(SectionPos.blockToSectionCoord(box.minX()),
                SectionPos.blockToSectionCoord(box.minZ()));
            ChunkPos boxMax = new ChunkPos(SectionPos.blockToSectionCoord(box.maxX()),
                SectionPos.blockToSectionCoord(box.maxZ()));
            List<ChunkPos> chunks = footprint(boxMin, boxMax, startChunk);
            ChunkPos first = chunks.get(0);
            ChunkPos last = chunks.get(chunks.size() - 1);
            MNapBase.LOGGER.info("footprint: start chunk {}, presence {}, start read {} us, real box {}, {} chunks from {} to {}, clipped {}",
                startChunk, presence == null ? "n/a" : presence, readMicros, box, chunks.size(), first, last,
                !first.equals(boxMin) || !last.equals(boxMax));
            int nowhere = 0;
            int failedScans = 0;
            int holderOnly = 0;
            int firstFullAnywhere = -1;
            int firstFullNowOrDisk = -1;
            long maxInhabited = 0;
            long scanMicrosTotal = 0;
            long scanMicrosLongest = 0;
            for (int i = 0; i < chunks.size(); i++) {
                ChunkState state = readChunk(level, chunks.get(i));
                scanMicrosTotal += state.scanMicros();
                scanMicrosLongest = Math.max(scanMicrosLongest, state.scanMicros());
                if (state.scanFailed()) {
                    failedScans++;
                }
                if (state.existsAnywhere()) {
                    MNapBase.LOGGER.info("footprint chunk {}", state.describe());
                } else {
                    nowhere++;
                }
                if (state.fullAnywhere() && firstFullAnywhere < 0) {
                    firstFullAnywhere = i;
                }
                if (state.fullByNowOrDisk() && firstFullNowOrDisk < 0) {
                    firstFullNowOrDisk = i;
                }
                if (state.fullAnywhere() && !state.fullByNowOrDisk()) {
                    holderOnly++;
                }
                maxInhabited = Math.max(maxInhabited, state.maxInhabited());
            }
            String prediction;
            if (presence != StructureCheckResult.CHUNK_LOAD_NEEDED) {
                prediction = "none (" + (presence == null ? "n/a" : presence) + ")";
            } else if (firstFullAnywhere < 0) {
                prediction = "new, holds";
            } else {
                prediction = "new, WRONG";
            }
            MNapBase.LOGGER.info("footprint verdict: (a) {}; (a) by getChunkNow + disk only {}; {} chunk(s) full only in the holder; "
                    + "(b) max inhabited {}; prediction {}; {} chunks, {} nowhere, {} scans failed, scans {} us in total, longest {} us",
                verdict(firstFullAnywhere, chunks), verdict(firstFullNowOrDisk, chunks), holderOnly, maxInhabited,
                prediction, chunks.size(), nowhere, failedScans, scanMicrosTotal, scanMicrosLongest);
            return true;

        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("footprint: failed for chunk {}", startChunk, e);
            return false;
        }
    }
    
    // The same for a point from MnA's own locate (ritual, compass searches vanilla runs, the capped fallback):
    // the first start chunk behind the point that holds a start. Server thread only (the holder reads need it).
    public static void probeLocated(ServerLevel level, Holder<Structure> structure, BlockPos locatePos,
            StructureCheckResult presence) {
        if (!level.getServer().isSameThread()) {
            MNapBase.LOGGER.info("footprint: skipped for locate point {}, not on the server thread", locatePos);
            return;
        }
        try {
            for (ChunkPos chunk : StructureTargets.startChunks(level, structure, locatePos)) {
                if (probe(level, structure, chunk, presence)) {
                    return;
                }
            }
            MNapBase.LOGGER.info("footprint: no start chunk behind locate point {}", locatePos);
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("footprint: failed for locate point {}", locatePos, e);
        }
    }


    // Every chunk from boxMin to boxMax, both corners included, clipped to the start chunk +/- 8.
    // Row by row: the first entry is the clipped low corner, the last the clipped high corner.
    private static List<ChunkPos> footprint(ChunkPos boxMin, ChunkPos boxMax, ChunkPos startChunk) {
        int minX = Math.max(boxMin.x, startChunk.x - REFERENCE_RANGE);
        int maxX = Math.min(boxMax.x, startChunk.x + REFERENCE_RANGE);
        int minZ = Math.max(boxMin.z, startChunk.z - REFERENCE_RANGE);
        int maxZ = Math.min(boxMax.z, startChunk.z + REFERENCE_RANGE);
        List<ChunkPos> chunks = new ArrayList<>();
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                chunks.add(new ChunkPos(x, z));
            }
        }
        return chunks;
    }
    // Reads one chunk three ways without loading it: getChunkNow, the holder (visible map, then the ones
    // being unloaded), and the saved data on disk.
    private static ChunkState readChunk(ServerLevel level, ChunkPos chunk) {
        boolean nowFull = level.getChunkSource().getChunkNow(chunk.x, chunk.z) != null;

        ChunkMapAccessor map = (ChunkMapAccessor) level.getChunkSource().chunkMap;
        ChunkHolder holder = map.mnapfixes$getVisibleChunkIfPresent(chunk.toLong());
        boolean unloading = false;
        if (holder == null) {
            holder = map.mnapfixes$getPendingUnloads().get(chunk.toLong());
            unloading = holder != null;
        }
        int holderLevel = holder == null ? -1 : holder.getTicketLevel();
        ChunkAccess held = holder == null ? null : holder.getLastAvailable();
        ChunkStatus holderStatus = held == null ? null : held.getStatus();
        long holderInhabited = 0;
        if (held instanceof ImposterProtoChunk imposter) {
            holderInhabited = imposter.getWrapped().getInhabitedTime();
        } else if (held != null) {
            holderInhabited = held.getInhabitedTime();
        }

        CollectFields fields = new CollectFields(new FieldSelector(StringTag.TYPE, "Status"),
            new FieldSelector(LongTag.TYPE, "InhabitedTime"));
        String diskStatus = null;
        long diskInhabited = 0;
        boolean scanFailed = false;
        long scanStart = System.nanoTime();
        try {
            level.getChunkSource().chunkMap.chunkScanner().scanChunk(chunk, fields).join();
            if (fields.getResult() instanceof CompoundTag saved) {
                diskStatus = saved.getString("Status");
                diskInhabited = saved.getLong("InhabitedTime");
            }
        } catch (RuntimeException e) {
            scanFailed = true;
            MNapBase.LOGGER.warn("footprint: scan failed for chunk {}", chunk, e);
        }
        long scanMicros = (System.nanoTime() - scanStart) / 1_000;

        return new ChunkState(chunk, nowFull, holderLevel, holderStatus, holderInhabited, unloading,
            diskStatus, diskInhabited, scanFailed, scanMicros);
    }
    // "NEW", or "NOT NEW" with the first full chunk (1-based, in the footprint's row-by-row order).
    private static String verdict(int firstFull, List<ChunkPos> chunks) {
        return firstFull < 0 ? "NEW" : "NOT NEW at #" + (firstFull + 1) + " " + chunks.get(firstFull);
    }

}