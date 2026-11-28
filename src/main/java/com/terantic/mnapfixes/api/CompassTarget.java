package com.terantic.mnapfixes.api;

import java.util.Locale;
import java.util.Optional;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;

// Where a compass target really is. pos is the center of the structure's box,
// or the biome sample. yQuality says how far to trust pos's Y; with UNKNOWN only X and Z mean anything.
public record CompassTarget(BlockPos pos, YQuality yQuality, Source source) {

    // The compound's key inside LodestonePos.
    public static final String TAG = "mnapfixes_target";

    // EXACT: every piece's height is final.  APPROXIMATE: a height estimated from the terrain generator, or a
    // biome's sample height.  UNKNOWN: no Y; only X and Z.
    public enum YQuality { EXACT, APPROXIMATE, UNKNOWN }

    // STRUCTURE_START: read from the structure start behind MnA's result.  BIOME: MnA's biome result itself.
    public enum Source { STRUCTURE_START, BIOME }

    // A biome result: the sample point itself; its Y is the height that matched, so approximate.
    public static CompassTarget biome(BlockPos pos) {
        return new CompassTarget(pos.immutable(), YQuality.APPROXIMATE, Source.BIOME);
    }

    // X, Y, Z as NbtUtils.writeBlockPos writes them (no Y when UNKNOWN), plus YQuality and
    // Source in lower case.
    public CompoundTag toTag() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("X", pos.getX());
        if (yQuality != YQuality.UNKNOWN) {
            tag.putInt("Y", pos.getY());
        }
        tag.putInt("Z", pos.getZ());
        tag.putString("YQuality", yQuality.name().toLowerCase(Locale.ROOT));
        tag.putString("Source", source.name().toLowerCase(Locale.ROOT));
        return tag;
    }

    // The reverse of toTag. Empty unless the tag is a complete target this version understands:
    // X and Z, a Y unless UNKNOWN (then Y reads as 0), and a YQuality and Source it knows.
    public static Optional<CompassTarget> fromTag(CompoundTag tag) {
        try {
            YQuality yQuality = YQuality.valueOf(tag.getString("YQuality").toUpperCase(Locale.ROOT));
            Source source = Source.valueOf(tag.getString("Source").toUpperCase(Locale.ROOT));
            if (!tag.contains("X", Tag.TAG_INT) || !tag.contains("Z", Tag.TAG_INT)
                    || (yQuality != YQuality.UNKNOWN && !tag.contains("Y", Tag.TAG_INT))) {
                return Optional.empty();
            }
            return Optional.of(new CompassTarget(
                new BlockPos(tag.getInt("X"), tag.getInt("Y"), tag.getInt("Z")), yQuality, source));
        } catch (IllegalArgumentException e) {
            // A YQuality or Source this version doesn't know, or none at all.
            return Optional.empty();
        }
    }
}
