package com.terantic.mnapfixes.api;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.eventbus.api.Event;

// Posted on MinecraftForge.EVENT_BUS (server thread) right after a paced compass search wrote its target to the stack.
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
