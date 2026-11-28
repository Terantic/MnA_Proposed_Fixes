package com.terantic.mnapfixes.search;

import com.terantic.mnapfixes.api.CompassTarget;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.Level;

// One-entry slot carrying a target from where it's worked out to MnA's setTrackedPosition, which runs next in the
// same server-thread call (compass delivery, MnA's compass search, the ritual's compass). Server thread only, so
// no locking. ThaumaturgicCompassMixin's setTrackedPosition hook takes it only for the exact result it was worked
// out for.
public final class TargetHandoff {

    // A target and what it was worked out for: the dimension, MnA's locate point, and the tracked ID.
    private record Pending(ResourceKey<Level> dimension, BlockPos pos, ResourceLocation key, CompassTarget target) {}

    private static Pending pending;

    // A null target empties the slot, so an older one can't be taken by mistake.
    public static void offer(ResourceKey<Level> dimension, BlockPos pos, ResourceLocation key, CompassTarget target) {
        pending = target == null ? null : new Pending(dimension, pos.immutable(), key, target);
    }

    // Empties the slot.  Called at server stop, and by the bench after its own locate, whose target no compass
    // takes.
    public static void clear() {
        pending = null;
    }

    // One shot: empties the slot; returns the target only when dimension, position, and key all match.
    public static CompassTarget take(ResourceKey<Level> dimension, BlockPos pos, ResourceLocation key) {
        Pending offered = pending;
        pending = null;
        if (offered != null && offered.dimension().equals(dimension) && offered.pos().equals(pos)
                && offered.key().equals(key)) {
            return offered.target();
        }
        return null;
    }
}
