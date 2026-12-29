package com.terantic.mnapfixes.search;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import com.mna.items.artifice.ThaumaturgicCompass;
import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.api.CompassTarget;
import com.terantic.mnapfixes.mixin.ScatteredFeaturePieceAccessor;
import com.terantic.mnapfixes.mixin.ShipwreckPieceAccessor;
import com.terantic.mnapfixes.mixin.StructurePlacementAccessor;
import com.terantic.mnapfixes.mixin.TemplateStructurePieceAccessor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckPieces;
import net.minecraftforge.server.ServerLifecycleHooks;

// Reads the structure start behind a found result: where is the structure--not the chunk corner per MnA.
// MnA's locate point is the start chunk's corner at Y 0 (plus the placement's offset).  This reads the start
// found there and works out the structure's real center and Y, as a CompassTarget.
public class StructureTargets {

    // The target behind a result, from what setTrackedPosition is told: a biome's is MnA's point itself, a
    // structure's is worked out from its start.  Null when there is none, or when this isn't the server thread
    // (reading a start can load a chunk).
    public static CompassTarget forResult(ResourceKey<Level> dimension, BlockPos pos, ResourceLocation key,
            ThaumaturgicCompass.TrackType type) {
        if (type == ThaumaturgicCompass.TrackType.Biome) {
            return CompassTarget.biome(pos);
        }
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (type != ThaumaturgicCompass.TrackType.Structure || server == null || !server.isSameThread()) {
            return null;
        }
        ServerLevel level = server.getLevel(dimension);
        if (level == null) {
            return null;
        }
        Holder<Structure> structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
            .getHolder(ResourceKey.create(Registries.STRUCTURE, key)).orElse(null);
        return structure == null ? null : probeLocated(level, structure, pos);
    }

    // Reads the start in this chunk, logs it, and returns its target (null: no start, or the read failed).
    public static CompassTarget probe(ServerLevel level, Holder<Structure> structure, ChunkPos chunk) {
        try {
            long start = System.nanoTime();
            ChunkAccess access = level.getChunk(chunk.x, chunk.z, ChunkStatus.STRUCTURE_STARTS);
            StructureStart found = level.structureManager().getStartForStructure(
                SectionPos.bottomOf(access), structure.value(), access);
            long readMs = (System.nanoTime() - start) / 1_000_000;
            if (found == null || !found.isValid()) {
                MNapBase.LOGGER.info("target probe: no start in chunk {} (status {}), read {} ms",
                    chunk, access.getStatus(), readMs);
                return null;
            }
            BoundingBox box = StructurePiece.createBoundingBox(found.getPieces().stream());
            String pieceClasses = found.getPieces().stream()
                .map(piece -> piece.getClass().getName())
                .distinct()
                .sorted()
                .collect(Collectors.joining(", "));
            MNapBase.LOGGER.info("target probe: chunk {} (status {}), read {} ms, type {}, {} pieces [{}]",
                chunk, access.getStatus(), readMs,
                level.registryAccess().registryOrThrow(Registries.STRUCTURE_TYPE).getKey(found.getStructure().type()),
                found.getPieces().size(), pieceClasses);
            BoundingBox real = realBox(level, found);
            MNapBase.LOGGER.info("target probe: pieces box {}, centre {}; real box {}, centre {}",
                box, box.getCenter(), real, real.getCenter());
            String saved = found.getPieces().stream()
                .map(StructureTargets::savedPlacement)
                .filter(Objects::nonNull)
                .collect(Collectors.joining("; "));
            if (!saved.isEmpty()) {
                MNapBase.LOGGER.info("target probe: saved placement [{}]", saved);
            }
            return target(level, found, real);
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("target probe: failed for chunk {}", chunk, e);
            return null;
        }
    }

    // The start's target: the center of its box, exact or approximate by PlacementEstimate's rules. If the
    // estimate fails, X and Z still come from the real box, with the Y unknown.
    private static CompassTarget target(ServerLevel level, StructureStart found, BoundingBox real) {
        try {
            long estimateStart = System.nanoTime();
            PlacementEstimate.Result estimate = PlacementEstimate.of(level, found);
            long estimateMs = (System.nanoTime() - estimateStart) / 1_000_000;
            CompassTarget target = new CompassTarget(estimate.box().getCenter(),
                estimate.exact() ? CompassTarget.YQuality.EXACT : CompassTarget.YQuality.APPROXIMATE,
                CompassTarget.Source.STRUCTURE_START);
            MNapBase.LOGGER.info("target: {} {} ({} ms, {} columns, rules [{}]), box {}",
                target.yQuality(), target.pos().toShortString(), estimateMs, estimate.columns(),
                estimate.rules(), estimate.box());
            return target;
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("target: estimate failed, Y unknown", e);
            return new CompassTarget(real.getCenter(), CompassTarget.YQuality.UNKNOWN,
                CompassTarget.Source.STRUCTURE_START);
        }
    }

    // The start behind a locate point, whichever search found it: the first start chunk that holds one.  Its own
    // try: this runs while MnA writes the result, and an exception here would break the compass or the ritual.
    public static CompassTarget probeLocated(ServerLevel level, Holder<Structure> structure, BlockPos locatePos) {
        try {
            for (ChunkPos chunk : startChunks(level, structure, locatePos)) {
                CompassTarget target = probe(level, structure, chunk);
                if (target != null) {
                    return target;
                }
            }
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("target probe: failed for locate point {}", locatePos, e);
        }
        return null;
    }

    // The chunks that can hold the start behind a locate point. A locate point is the start chunk's corner at Y=0
    // plus the placement's locate_offset (StructurePlacement.getLocatePos), so taking the offset off again gives
    // the chunk exactly. Only chunks the placement really uses count (isStructureChunk, vanilla's own test before
    // it builds a start), so a made-up point, such as a stand-in result at the world border, reads
    // nothing.
    public static List<ChunkPos> startChunks(ServerLevel level, Holder<Structure> structure, BlockPos locatePos) {
        ChunkGeneratorStructureState state = level.getChunkSource().getGeneratorState();
        List<ChunkPos> chunks = new ArrayList<>();
        for (StructurePlacement placement : state.getPlacementsForStructure(structure)) {
            ChunkPos chunk = new ChunkPos(locatePos.subtract(
                ((StructurePlacementAccessor) placement).mnapfixes$locateOffset()));
            if (placement.isStructureChunk(state, chunk.x, chunk.z) && !chunks.contains(chunk)) {
                chunks.add(chunk);
            }
        }
        return chunks;
    }

    // The structure's *real* X/Z extent (for some types its Y is still vanilla's placeholder; PlacementEstimate
    // works out the Y).  Jigsaw and template pieces get their box rebuilt from their template, the way loading the
    // chunk does: while a structure is assembled, a jigsaw piece's box is grown upward to reserve room for its
    // children, and placing an igloo moves its box, and neither survives a reload.  Every other piece's box is
    // used as it is.
    public static BoundingBox realBox(ServerLevel level, StructureStart start) {
        return BoundingBox.encapsulatingBoxes(start.getPieces().stream().map(piece -> pieceBox(level, piece)).toList())
            .orElseThrow();
    }

    // One piece's real box: jigsaw and template pieces rebuilt from their template, any other piece as saved.
    public static BoundingBox pieceBox(ServerLevel level, StructurePiece piece) {
        if (piece instanceof PoolElementStructurePiece jigsaw) {
            return jigsaw.getElement().getBoundingBox(level.getStructureManager(),
                jigsaw.getPosition(), jigsaw.getRotation());
        }
        if (piece instanceof TemplateStructurePiece) {
            TemplateStructurePieceAccessor template = (TemplateStructurePieceAccessor) piece;
            return template.mnapfixes$getTemplate().getBoundingBox(template.mnapfixes$getPlaceSettings(),
                template.mnapfixes$getTemplatePosition());
        }
        return piece.getBoundingBox();
    }

    // What a piece remembers about its placement, for the log: a scattered piece's height (-1 = not placed yet),
    // a template piece's template and position (Y 90 is vanilla's placeholder for some types), and whether a
    // shipwreck is beached.  Null for every other piece.
    private static String savedPlacement(StructurePiece piece) {
        if (piece instanceof ScatteredFeaturePiece) {
            return "HPos " + ((ScatteredFeaturePieceAccessor) piece).mnapfixes$getHeightPosition();
        }
        if (piece instanceof TemplateStructurePiece) {
            TemplateStructurePieceAccessor template = (TemplateStructurePieceAccessor) piece;
            String text = template.mnapfixes$getTemplateName() + " at "
                + template.mnapfixes$getTemplatePosition().toShortString();
            if (piece instanceof ShipwreckPieces.ShipwreckPiece) {
                text += ", beached " + ((ShipwreckPieceAccessor) piece).mnapfixes$isBeached();
            }
            return text;
        }
        return null;
    }
}
