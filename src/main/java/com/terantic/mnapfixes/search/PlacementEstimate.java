package com.terantic.mnapfixes.search;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import com.terantic.mnapfixes.mixin.ShipwreckPieceAccessor;
import com.terantic.mnapfixes.mixin.TemplateStructurePieceAccessor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidPiece;
import net.minecraft.world.level.levelgen.structure.structures.IglooPieces;
import net.minecraft.world.level.levelgen.structure.structures.OceanRuinPieces;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckPieces;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

// Where vanilla puts the pieces whose height is only decided at placement, using the terrain
// generator's heights instead of the world's (the generator gives the same answer before and after placement).
// Each rule copies that piece class's own postProcess.  Log only for now.
public class PlacementEstimate {

    // The estimated box of the whole structure, the rules used, and how many generator columns were read.
    public record Result(BoundingBox box, String rules, int columns) {}

    // One generator height; pieces that share a column read it once.
    private record Column(Heightmap.Types type, int x, int z) {}

    private final ServerLevel level;
    private final Map<Column, Integer> heights = new HashMap<>();
    private final TreeSet<String> rules = new TreeSet<>();

    private PlacementEstimate(ServerLevel level) {
        this.level = level;
    }

    public static Result of(ServerLevel level, StructureStart start) {
        PlacementEstimate estimate = new PlacementEstimate(level);
        List<BoundingBox> boxes = new ArrayList<>();
        for (StructurePiece piece : start.getPieces()) {
            boxes.add(estimate.pieceBox(piece, start));
        }
        return new Result(BoundingBox.encapsulatingBoxes(boxes).orElseThrow(),
            String.join(", ", estimate.rules), estimate.heights.size());
    }


    // One piece's box where its own placement rule would put it.  Always moved(), never move():
    // move() changes the piece's *own* box.
    private BoundingBox pieceBox(StructurePiece piece, StructureStart start) {
        BoundingBox box = StructureTargets.pieceBox(level, piece);
        if (piece instanceof DesertPyramidPiece) {
            // Lowest ground over the footprint, minus a random 0-2 (we take 1).
            rules.add("lowest ground");
            int y = lowest(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, box.minX(), box.minZ(), box.maxX(), box.maxZ()) - 1;
            return box.moved(0, y - box.minY(), 0);
        }
        if (piece instanceof ScatteredFeaturePiece) {
            // Swamp hut, jungle temple--average ground over footprint.
            rules.add("average ground");
            int y = average(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, box.minX(), box.minZ(), box.maxX(), box.maxZ());
            return box.moved(0, y - box.minY(), 0);
        }
        if (piece instanceof ShipwreckPieces.ShipwreckPiece) {
            TemplateStructurePieceAccessor template = (TemplateStructurePieceAccessor) piece;
            BlockPos from = template.mnapfixes$getTemplatePosition();
            Vec3i size = template.mnapfixes$getTemplate().getSize();
            int toX = from.getX() + size.getX() - 1;
            int toZ = from.getZ() + size.getZ() - 1;
            int y;
            if (((ShipwreckPieceAccessor) piece).mnapfixes$isBeached()) {
                // Lowest surface over the unrotated footprint, minus half the height, minus a random 0-2 (we use 1 here).
                rules.add("beached shipwreck");
                y = lowest(Heightmap.Types.WORLD_SURFACE_WG, from.getX(), from.getZ(), toX, toZ) - size.getY() / 2 - 1;
            } else {
                // Average sea floor over the unrotated footprint
                rules.add("shipwreck");
                y = average(Heightmap.Types.OCEAN_FLOOR_WG, from.getX(), from.getZ(), toX, toZ);
            }
            return box.moved(0, y - from.getY(), 0);
        }
        if (piece instanceof OceanRuinPieces.OceanRuinPiece) {
            // Sea floor at the template column--vanilla then refines it from the real blocks--which we can't.
            rules.add("ocean ruin");
            BlockPos from = ((TemplateStructurePieceAccessor) piece).mnapfixes$getTemplatePosition();
            int y = height(Heightmap.Types.OCEAN_FLOOR_WG, from.getX(), from.getZ());
            return box.moved(0, y - from.getY(), 0);
        }
        if (piece instanceof IglooPieces.IglooPiece) {
            rules.add("igloo");
            return box.moved(0, iglooShift(start), 0);
        }
        if (piece instanceof BuriedTreasurePieces.BuriedTreasurePiece) {
            // Sea floor at the chest column--which vanilla digs down to stone--which we can't do.
            rules.add("buried treasure");
            int y = height(Heightmap.Types.OCEAN_FLOOR_WG, box.minX(), box.minZ());
            return box.moved(0, y - box.minY(), 0);
        }
        // Jigsaw, fortress, stronghold, etc - The height was set when the structure was built.
        rules.add("as built");
        return box;
    }

    // Every igloo piece moves by the same amount: the surface at the top piece's door column, minus 90, minus 1
    // (IglooPieces.IglooPiece.postProcess).
    private int iglooShift(StructureStart start) {
        for (StructurePiece piece: start.getPieces()) {
            if (piece instanceof IglooPieces.IglooPiece) {
                TemplateStructurePieceAccessor top = (TemplateStructurePieceAccessor) piece;
                if (top.mnapfixes$getTemplateName().equals("minecraft:igloo/top")) {
                    BlockPos door = top.mnapfixes$getTemplatePosition().offset(
                        StructureTemplate.calculateRelativePosition(top.mnapfixes$getPlaceSettings(), new BlockPos(3, 0, 0)));
                return height (Heightmap.Types.WORLD_SURFACE_WG, door.getX(), door.getZ())
                    - IglooPieces.GENERATION_HEIGHT - 1;
                }
            }
        }
        throw new IllegalStateException("igloo without a top piece");
    }

    // The terrain generator's height at one column (first free block above it) read once per call.
    private int height(Heightmap.Types type, int x, int z) {
        return heights.computeIfAbsent(new Column(type, x, z), column -> level.getChunkSource().getGenerator()
            .getBaseHeight(x, z, type, level, level.getChunkSource().randomState()));
    }

    // A footprint's 4 corners + center. Vanilla reads every column; on the generator that's way too costly.
    private int[] footprint(Heightmap.Types type, int minX, int minZ, int maxX, int maxZ) {
        return new int[] {
            height(type, minX, minZ), height(type, maxX, minZ), height(type, minX, maxZ), height(type, maxX, maxZ),
            height(type, (minX + maxX) / 2, (minZ + maxZ) / 2)
        };
    }

    private int lowest(Heightmap.Types type, int minX, int minZ, int maxX, int maxZ) {
        return Arrays.stream(footprint(type, minX, minZ, maxX, maxZ)).min().getAsInt();
    }

    private int average(Heightmap.Types type, int minX, int minZ, int maxX, int maxZ) {
        int[] columns = footprint(type, minX, minZ, maxX, maxZ);
        return Arrays.stream(columns).sum() / columns.length;
    }
}
