package com.terantic.mnapfixes.search;

import java.util.stream.Collectors;
import java.util.Objects;

import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.mixin.ScatteredFeaturePieceAccessor;
import com.terantic.mnapfixes.mixin.ShipwreckPieceAccessor;
import com.terantic.mnapfixes.mixin.TemplateStructurePieceAccessor;

import net.minecraft.core.Holder;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkStatus;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;
import net.minecraft.world.level.levelgen.structure.TemplateStructurePiece;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckPieces;

// Reads the structure start behind a found result: where is the structure--not the chunk corner per MnA.
public class StructureTargets {

    // SLog only: what the start in this chunk looks like.
    public static void probe(ServerLevel level, Holder<Structure> structure, ChunkPos chunk) {
        try {
            long start = System.nanoTime();
            ChunkAccess access = level.getChunk(chunk.x, chunk.z, ChunkStatus.STRUCTURE_STARTS);
            StructureStart found = level.structureManager().getStartForStructure(
                SectionPos.bottomOf(access), structure.value(), access);
            long readMs = (System.nanoTime() - start) / 1_000_000;
            if (found == null || !found.isValid()) {
                MNapBase.LOGGER.info("target probe: no start in chunk {} (status {}), read {} ms",
                    chunk, access.getStatus(), readMs);
                return;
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
            long estimateStart = System.nanoTime();
            PlacementEstimate.Result estimate = PlacementEstimate.of(level, found);
            long estimateMs = (System.nanoTime() - estimateStart) / 1_000_000;
            MNapBase.LOGGER.info("target estimate: {} ms, {} columns, rules [{}]; box {}, centre {}",
                estimateMs, estimate.columns(), estimate.rules(), estimate.box(), estimate.box().getCenter());



        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("target probe: failed for chunk {}", chunk, e);
        }
    }

    // The structure's *real* extent. Jigsaw and template pieces get their box rebuilt the way loading the chunk
    // does (a jigsaw piece's assembly room and an igloo's placement move exist in memory only); every other piece's
    // box is used as it is.
    public static BoundingBox realBox(ServerLevel level, StructureStart start) {
        return BoundingBox.encapsulatingBoxes(start.getPieces().stream()
                .map(piece -> pieceBox(level, piece))
                .toList())
            .orElseThrow();
    }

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

    // What a piece remembers about its placement: a scattered piece's height (-1 = not placed yet),
    // a template piece's template and position (Y 90 = vanilla's placeholder). Null for every other piece.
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
