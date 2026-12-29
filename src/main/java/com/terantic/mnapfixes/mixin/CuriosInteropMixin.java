package com.terantic.mnapfixes.mixin;

import java.util.Optional;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import org.spongepowered.asm.mixin.Unique;

import com.mna.interop.CuriosInterop;
import com.terantic.mnapfixes.MNapBase;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.Item;

import top.theillusivec4.curios.api.CuriosApi;
import top.theillusivec4.curios.api.SlotResult;
import top.theillusivec4.curios.api.SlotTypePreset;
import top.theillusivec4.curios.api.type.capability.ICuriosItemHandler;

@SuppressWarnings("removal")
@Mixin(value = CuriosInterop.class, remap = false)
public abstract class CuriosInteropMixin {

    @Inject(method = "IsItemInCurioSlot", at = @At("RETURN"), cancellable = true)
    private static void mnapfixes$acceptGenericSlot(Item item, LivingEntity entity, SlotTypePreset slot,
            CallbackInfoReturnable<Boolean> cir) {
        if (!cir.getReturnValue() && mnapfixes$find(item, entity, slot).isPresent()) {
            cir.setReturnValue(true);
        }
    }

    // Since 4.0.2, MnA finds the curio here, both to ask whether it's worn and to damage it.  Without this, a charm in
    // the generic slot would save its wearer and never be used up.  MnA 4.0.1 doesn't have this method, and damages a
    // curio in any slot, hence require = 0.
    @Inject(method = "FindInCurioSlot", at = @At("RETURN"), cancellable = true, require = 0)
    private static void mnapfixes$findGenericSlot(Item item, LivingEntity entity, SlotTypePreset slot,
            CallbackInfoReturnable<Optional<SlotResult>> cir) {
        if (cir.getReturnValue().isEmpty()) {
            cir.setReturnValue(mnapfixes$find(item, entity, slot));
        }
    }

    @Unique
    private static Optional<SlotResult> mnapfixes$find(Item item, LivingEntity entity, SlotTypePreset slot) {
        Optional<ICuriosItemHandler> inventory = CuriosApi.getCuriosInventory(entity).resolve();
        if (inventory.isEmpty()) {
            return Optional.empty();
        }

        for (SlotResult result : inventory.get().findCurios(item)) {
            String id = result.slotContext().identifier();
            if (id.equalsIgnoreCase(slot.getIdentifier()) || id.equals("curio")) {
                MNapBase.LOGGER.debug("CuriosInterop: {} found in slot '{}' (asked for '{}')",
                    item, id, slot.getIdentifier());
                return Optional.of(result);
            }
        }
        return Optional.empty();
    }
}
