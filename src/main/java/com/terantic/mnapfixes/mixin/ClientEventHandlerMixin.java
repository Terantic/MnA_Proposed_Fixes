package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mna.api.items.ITieredItem;
import com.mna.events.ClientEventHandler;
import com.terantic.mnapfixes.tier.TierRules;

import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

@Mixin(value = ClientEventHandler.class, remap = false)
public abstract class ClientEventHandlerMixin {

    @WrapOperation(
        method = "onTooltipRender",
        at = @At(value = "INVOKE",
                 target = "Lcom/mna/api/items/ITieredItem;getTier(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;)I")) 
    private static int mnapfixes$stableTier(ITieredItem<?> item, Level world, ItemStack stack,
            Operation<Integer> original) {
        return TierRules.getTier(item, world, stack);
    }
}
