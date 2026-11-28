package com.terantic.mnapfixes.search;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.terantic.mnapfixes.mixin.ScatteredFeaturePieceAccessor;
import com.terantic.mnapfixes.mixin.ShipwreckPieceAccessor;
import com.terantic.mnapfixes.mixin.TemplateStructurePieceAccessor;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.levelgen.structure.PoolElementStructurePiece;
import net.minecraft.world.level.levelgen.structure.ScatteredFeaturePiece;
import net.minecraft.world.level.levelgen.structure.StructurePiece;
import net.minecraft.world.level.levelgen.structure.StructureStart;
import net.minecraft.world.level.levelgen.structure.StructureType;
import net.minecraft.world.level.levelgen.structure.structures.BuriedTreasurePieces;
import net.minecraft.world.level.levelgen.structure.structures.DesertPyramidPiece;
import net.minecraft.world.level.levelgen.structure.structures.IglooPieces;
import net.minecraft.world.level.levelgen.structure.structures.OceanRuinPieces;
import net.minecraft.world.level.levelgen.structure.structures.ShipwreckPieces;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate;

// Where a structure's pieces really are: the saved box where it is final, otherwise where vanilla's own placement
// rule would put the piece, using the terrain generator's heights (the same answer before and after placement).
// Any estimated piece makes the whole result approximate.
public class PlacementEstimate {

    // The estimated box of the whole structure, the rules used, how many generator columns were read, and whether
    // every piece's box was final (exact).
    public record Result(BoundingBox box, String rules, int columns, boolean exact) {}

    // One generator height; pieces that share a column read it once.
    private record Column(Heightmap.Types type, int x, int z) {}

    // The Y vanilla builds shipwrecks, ocean ruins, igloos, and buried treasure at, until placement sets the real one.
    private static final int PLACEHOLDER_Y = 90;

    // Types whose pieces get their Y when the structure is assembled and never move at placement. Jigsaw isn't
    // listed: its piece class catches it, modded jigsaw types included.
    private static final Set<StructureType<?>> ASSEMBLY_TYPES = Set.of(StructureType.FORTRESS,
        StructureType.STRONGHOLD, StructureType.MINESHAFT, StructureType.OCEAN_MONUMENT,
        StructureType.WOODLAND_MANSION, StructureType.END_CITY, StructureType.RUINED_PORTAL,
        StructureType.NETHER_FOSSIL);

    // Modded types that behave the same way (found by reading their bytecode): every piece's box is set while the
    // structure is assembled and never changes at placement.  Matched by registry ID, since the addon can't
    // compile against them.
    private static final Set<ResourceLocation> MODDED_ASSEMBLY_TYPES = Set.of(
        ResourceLocation.fromNamespaceAndPath("bettermineshafts", "mineshaft"),
        ResourceLocation.fromNamespaceAndPath("betterdungeons", "spider_dungeon"));

    // Pieces whose box is a reservation, not their shape: Better Mineshafts' entrance reserves its column up to
    // the world's top and builds only as far as the surface. Left out of the structure's box.
    private static final Set<ResourceLocation> RESERVATION_PIECES = Set.of(
        ResourceLocation.fromNamespaceAndPath("bettermineshafts", "bmsverticalentrance"));

    // One estimate's state: the level, the generator heights read so far, the rules used, and whether every box
    // is final.
    private final ServerLevel level;
    private final Map<Column, Integer> heights = new HashMap<>();
    private final TreeSet<String> rules = new TreeSet<>();
    private boolean exact = true;

    private PlacementEstimate(ServerLevel level) {
        this.level = level;
    }

    // Every piece's box by its own rule, merged into one; reservation pieces left out.
    public static Result of(ServerLevel level, StructureStart start) {
        PlacementEstimate estimate = new PlacementEstimate(level);
        List<BoundingBox> boxes = new ArrayList<>();
        for (StructurePiece piece : start.getPieces()) {
            ResourceLocation pieceType = level.registryAccess().registryOrThrow(Registries.STRUCTURE_PIECE)
                .getKey(piece.getType());
            if (RESERVATION_PIECES.contains(pieceType)) {
                estimate.rules.add("left out " + pieceType);
                continue;
            }
            boxes.add(estimate.pieceBox(piece, start));
        }
        return new Result(BoundingBox.encapsulatingBoxes(boxes).orElseThrow(),
            String.join(", ", estimate.rules), estimate.heights.size(), estimate.exact);
    }

    // One piece's box where its own placement rule would put it.  Always moved(), never move(): move() changes
    // the box in place, and for most pieces that box is the piece's *own*.
    private BoundingBox pieceBox(StructurePiece piece, StructureStart start) {
        BoundingBox box = StructureTargets.pieceBox(level, piece);
        if (piece instanceof PoolElementStructurePiece) {
            return saved("jigsaw", box);
        }
        if (piece instanceof ScatteredFeaturePiece) {
            if (((ScatteredFeaturePieceAccessor) piece).mnapfixes$getHeightPosition() >= 0) {
                return saved("placed scattered", box);
            }
            if (piece instanceof DesertPyramidPiece) {
                // Lowest ground over the footprint, minus a random 0-2; the estimate takes 1.
                int y = lowest(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, box.minX(), box.minZ(), box.maxX(),
                    box.maxZ()) - 1;
                return estimated("lowest ground", box.moved(0, y - box.minY(), 0));
            }
            // Swamp hut, jungle temple: average ground over the footprint.
            int y = average(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, box.minX(), box.minZ(), box.maxX(), box.maxZ());
            return estimated("average ground", box.moved(0, y - box.minY(), 0));
        }
        if (piece instanceof ShipwreckPieces.ShipwreckPiece) {
            TemplateStructurePieceAccessor template = (TemplateStructurePieceAccessor) piece;
            BlockPos from = template.mnapfixes$getTemplatePosition();
            if (from.getY() != PLACEHOLDER_Y) {
                return saved("placed shipwreck", box);
            }
            Vec3i size = template.mnapfixes$getTemplate().getSize();
            int toX = from.getX() + size.getX() - 1;
            int toZ = from.getZ() + size.getZ() - 1;
            if (((ShipwreckPieceAccessor) piece).mnapfixes$isBeached()) {
                // Lowest surface over the unrotated footprint, minus half the height, minus a random 0-2; the
                // estimate takes 1.
                int y = lowest(Heightmap.Types.WORLD_SURFACE_WG, from.getX(), from.getZ(), toX, toZ)
                    - size.getY() / 2 - 1;
                return estimated("beached shipwreck", box.moved(0, y - from.getY(), 0));
            }
            // Average sea floor over the unrotated footprint.
            int y = average(Heightmap.Types.OCEAN_FLOOR_WG, from.getX(), from.getZ(), toX, toZ);
            return estimated("shipwreck", box.moved(0, y - from.getY(), 0));
        }
        if (piece instanceof OceanRuinPieces.OceanRuinPiece) {
            BlockPos from = ((TemplateStructurePieceAccessor) piece).mnapfixes$getTemplatePosition();
            if (from.getY() != PLACEHOLDER_Y) {
                return saved("placed ocean ruin", box);
            }
            // Sea floor at the template column; vanilla then refines it from the real blocks, which we can't.
            int y = height(Heightmap.Types.OCEAN_FLOOR_WG, from.getX(), from.getZ());
            return estimated("ocean ruin", box.moved(0, y - from.getY(), 0));
        }
        if (piece instanceof IglooPieces.IglooPiece) {
            // Never saved: placement moves the igloo to the surface, then puts Y 90 back.
            return estimated("igloo", box.moved(0, iglooShift(start), 0));
        }
        if (piece instanceof BuriedTreasurePieces.BuriedTreasurePiece) {
            if (box.minY() != PLACEHOLDER_Y) {
                // Placed: the box is now the chest itself.
                return saved("placed buried treasure", box);
            }
            // Sea floor at the chest column; vanilla then digs down to stone, which we can't.
            int y = height(Heightmap.Types.OCEAN_FLOOR_WG, box.minX(), box.minZ());
            return estimated("buried treasure", box.moved(0, y - box.minY(), 0));
        }
        ResourceLocation type = level.registryAccess().registryOrThrow(Registries.STRUCTURE_TYPE)
            .getKey(start.getStructure().type());
        if (ASSEMBLY_TYPES.contains(start.getStructure().type()) || MODDED_ASSEMBLY_TYPES.contains(type)) {
            // Fortress, stronghold, Better Mineshafts, etc.: the Y was set when the structure was assembled.
            return saved("as built", box);
        }
        // Not classified yet (a modded type, or a vanilla one Lithostitched wraps): the box as saved, labelled
        // approximate, with the type named in the rules so it can be classified.
        return estimated("unclassified " + type, box);
    }

    // A piece whose saved box is final.
    private BoundingBox saved(String rule, BoundingBox box) {
        rules.add(rule);
        return box;
    }

    // A piece whose box is only estimated; the whole result becomes approximate.
    private BoundingBox estimated(String rule, BoundingBox box) {
        rules.add(rule);
        exact = false;
        return box;
    }

    // Every igloo piece moves by the same amount: the surface at the top piece's door column, minus 90, minus 1
    // (IglooPieces.IglooPiece.postProcess).
    private int iglooShift(StructureStart start) {
        for (StructurePiece piece : start.getPieces()) {
            if (piece instanceof IglooPieces.IglooPiece) {
                TemplateStructurePieceAccessor top = (TemplateStructurePieceAccessor) piece;
                if (top.mnapfixes$getTemplateName().equals("minecraft:igloo/top")) {
                    BlockPos door = top.mnapfixes$getTemplatePosition().offset(
                        StructureTemplate.calculateRelativePosition(top.mnapfixes$getPlaceSettings(),
                            new BlockPos(3, 0, 0)));
                    return height(Heightmap.Types.WORLD_SURFACE_WG, door.getX(), door.getZ())
                        - IglooPieces.GENERATION_HEIGHT - 1;
                }
            }
        }
        throw new IllegalStateException("igloo without a top piece");
    }

    // The terrain generator's height at one column (the first free block above it), read once per estimate.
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

    // The lowest of the footprint's five heights.
    private int lowest(Heightmap.Types type, int minX, int minZ, int maxX, int maxZ) {
        return Arrays.stream(footprint(type, minX, minZ, maxX, maxZ)).min().getAsInt();
    }

    // The average of the footprint's five heights, rounded down.
    private int average(Heightmap.Types type, int minX, int minZ, int maxX, int maxZ) {
        int[] columns = footprint(type, minX, minZ, maxX, maxZ);
        return Arrays.stream(columns).sum() / columns.length;
    }
}
