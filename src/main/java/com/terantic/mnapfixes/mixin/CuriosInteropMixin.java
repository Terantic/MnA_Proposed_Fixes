package com.terantic.mnapfixes.mixin;

import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.mna.interop.CuriosInterop;
import com.terantic.mnapfixes.MNapBase;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;

import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotResult;
import top.theillusivec4.curios.api.SlotTypePreset;
import top.theillusivec4.curios.api.type.capability.ICuriosItemHandler;

// MnA checks for a curio only in its named slot (ring, necklace, ...), so one worn in Curios'
// generic 'curio' slot didn't count.  This makes it so generics *also* work.
// As written, they do not.  This nudges that to play nice.
@Mixin(value = CuriosInterop.class, remap = false)
public abstract class CuriosInteropMixin {

    @SuppressWarnings("removal")
    @Inject(method = "IsItemInCurioSlot", at = @At("RETURN"), cancellable = true)
    private static void mnapfixes$acceptGenericSlot(Item item, LivingEntity entity, SlotTypePreset slot,
            CallbackInfoReturnable<Boolean> cir) {
        if (cir.getReturnValue()) {
            return;
        }

        Optional<ICuriosItemHandler> inventory = CuriosApi.getCuriosInventory(entity).resolve();
        if (inventory.isEmpty()) {
            return;
        }

        for (SlotResult result : inventory.get().findCurios(item)) {
            String id = result.slotContext().identifier();
            if (id.equalsIgnoreCase(slot.getIdentifier()) || id.equals("curio")) {
                MNapBase.LOGGER.debug("IsItemInCurioSlot: {} found in slot '{}' (asked for '{}')",
                    item, id, slot.getIdentifier());
                cir.setReturnValue(true);
                return;
            }
        }
    }
}
