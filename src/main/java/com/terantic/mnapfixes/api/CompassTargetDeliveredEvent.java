package com.terantic.mnapfixes.api;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;

import net.minecraftforge.eventbus.api.Event;

// Posted on MinecraftForge.EVENT_BUS (server thread) right after a compass search wrote
// its result to the stack: MnA's own search, or the addon's paced one.  A Ritual of
// Locating doesn't post it, because its result is a new compass that nobody holds yet.
// target is the position MnA tracks (for a structure, MnA's locate point; for a biome,
// the matching sample); the true target, when one was worked out, is read with
// CompassTargets.get(stack).  key is the tracked structure or biome ID.
public class CompassTargetDeliveredEvent extends Event {

    private final ServerPlayer player;
    private final ItemStack stack;
    private final ResourceLocation key;
    private final BlockPos target;

    public CompassTargetDeliveredEvent(ServerPlayer player, ItemStack stack, ResourceLocation key, BlockPos target) {
        this.player = player;
        this.stack = stack;
        this.key = key;
        this.target = target;
    }

    public ServerPlayer getPlayer() {
        return player;
    }

    public ItemStack getStack() {
        return stack;
    }

    public ResourceLocation getKey() {
        return key;
    }

    public BlockPos getTarget() {
        return target;
    }
}
