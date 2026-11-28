package com.terantic.mnapfixes.api;

import java.util.Optional;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.world.item.CompassItem;
import net.minecraft.world.item.ItemStack;

// Reads the true target the addon wrote into a compass (LodestonePos.mnapfixes_target), for code that compiles
// against the addon. Anything else can read the same NBT directly.
public final class CompassTargets {

    private CompassTargets() {}

    // Empty when there is no target: never searched, the target couldn't be worked out, or it was written by
    // something else. MnA replaces LodestonePos with each new result, so a target found here belongs to the
    // position LodestonePos holds now.
    public static Optional<CompassTarget> get(ItemStack stack) {
        CompoundTag tag = stack.getTag();
        if (tag == null || !tag.contains(CompassItem.TAG_LODESTONE_POS, Tag.TAG_COMPOUND)) {
            return Optional.empty();
        }
        CompoundTag lodestone = tag.getCompound(CompassItem.TAG_LODESTONE_POS);
        if (!lodestone.contains(CompassTarget.TAG, Tag.TAG_COMPOUND)) {
            return Optional.empty();
        }
        return CompassTarget.fromTag(lodestone.getCompound(CompassTarget.TAG));
    }
}
