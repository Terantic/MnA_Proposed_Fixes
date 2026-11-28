package com.terantic.mnapfixes.search;

import java.util.List;

import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.mixin.ChunkMapAccessor;

import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;
import net.minecraft.world.level.levelgen.structure.StructureStart;

// Dev tool: reads a found structure's whole footprint three ways, logs each chunk any of them
// knows, and both verdicts, then FootprintCheck's answer as a cross-check. Only /mnapfixes newsearch calls it.
// The three ways: the chunk in memory now (getChunkNow), its chunk holder (which still shows a full chunk that
// has dropped below full ticket level), and the saved data on disk.
public class FootprintProbe {

    // One footprint chunk, read three ways. holderLevel is -1 when no holder exists;
    // diskStatus is null when the disk has no data for the chunk.
    private record ChunkState(ChunkPos chunk, boolean nowFull,
            int holderLevel, ChunkStatus holderStatus, long holderInhabited, boolean unloading,
            String diskStatus, long diskInhabited, boolean scanFailed, long scanMicros) {
        // True when any source knows the chunk (or its scan failed): only those get a log line.
        boolean existsAnywhere() {
            return nowFull || holderStatus != null || diskStatus != null || scanFailed;
        }

        // The chunk's log line.
        String describe() {
            String holder = holderLevel < 0 ? "-"
                : (unloading ? "unloading, " : "") + "lvl " + holderLevel + " " + holderStatus + " inh "
                    + holderInhabited;
            String disk = scanFailed ? "scan failed"
                : diskStatus == null ? "none"
                : diskStatus + " inh " + diskInhabited;
            return chunk + ": now " + (nowFull ? "full" : "-") + " | holder " + holder
                + " | disk " + disk + " (" + scanMicros + " us)";
        }

        // Verdict (a), FootprintCheck's test: any source shows the chunk full.  FootprintCheck also counts a
        // failed scan as full; here a failed scan is only counted and logged.
        boolean fullAnywhere() {
            return nowFull || holderStatus == ChunkStatus.FULL || FootprintCheck.FULL_ON_DISK.equals(diskStatus);
        }

        // The test as first designed: getChunkNow, then the disk. Misses full chunks only the holder shows.
        boolean fullByNowOrDisk() {
            return nowFull || FootprintCheck.FULL_ON_DISK.equals(diskStatus);
        }

        // Verdict (b), logged for the record only: the larger of memory's and disk's inhabited time (how long
        // players have spent near the chunk).
        long maxInhabited() {
            return Math.max(holderInhabited, diskInhabited);
        }
    }

    // Reads the start again (timed), works out its footprint and logs it, then FootprintCheck's verdict.
    // presence is the engine's answer for the result (null prints as "n/a").  False when there is no start or
    // the read failed.  Never throws: it runs in the search's end callback.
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
            List<ChunkPos> chunks = FootprintCheck.footprint(box, startChunk);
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
            FootprintCheck.Verdict check = FootprintCheck.test(level, structure, startChunk);
            MNapBase.LOGGER.info("footprint check: {}, {}", check.isNew() ? "NEW" : "NOT NEW", check.why());
            return true;
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("footprint: failed for chunk {}", startChunk, e);
            return false;
        }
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
