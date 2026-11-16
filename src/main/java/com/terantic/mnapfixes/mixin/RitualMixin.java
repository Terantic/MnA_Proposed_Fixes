package com.terantic.mnapfixes.mixin;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.mna.api.rituals.RitualEffect;
import com.mna.entities.rituals.Ritual;
import com.mna.items.ItemInit;
import com.mna.recipes.rituals.RitualRecipe;
import com.mna.rituals.effects.RitualEffectLocate;
import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.search.SearchJob;
import com.terantic.mnapfixes.search.LocateHandoff;
import com.terantic.mnapfixes.search.RitualProgress;
import com.terantic.mnapfixes.visual.RitualVisuals;

import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.levelgen.structure.Structure;

@Mixin(value = Ritual.class, remap = false)
public abstract class RitualMixin {

    @Shadow 
    protected abstract NonNullList<RitualEffect> getHandlers();

    // Don't mind me, just making a per-ritual state here to add.
    @Unique
    private boolean mnapfixes$routed;

    @Unique
    private SearchJob mnapfixes$job;

    @Inject(method = "logic_processRitual", at = @At("HEAD"), cancellable = true)
    private void mnapfixes$onProcessRitual(CallbackInfo ci) {
        Ritual self = (Ritual) (Object) this;

        // Let's see if this is a locate ritual first though
        if (!mnapfixes$routed) {
            mnapfixes$routed = true;
            boolean locate = false;
            for (RitualEffect effect : getHandlers()) {
                if (effect instanceof RitualEffectLocate) {
                    locate = true;
                }
            }
            RitualRecipe recipe = self.getCurrentRitual();
            MNapBase.LOGGER.info("processRitual: {} at {}, locate={}, stage tick {}",
                recipe == null ? "unknown recipe" : recipe.getId(),
                self.blockPosition(), locate, self.getStageTicks());
            
            if (locate && self.level() instanceof ServerLevel level) {
                try {
                    Holder<Structure> structure = mnapfixes$routeSearch(self, level);
                    if (structure != null) {
                        // we're looking 100 rings deep, not skipping over claimed ones, using MnA's own values.
                        mnapfixes$job = new SearchJob(level, structure, SearchJob.soleRandomSpread(level, structure),
                            self.blockPosition(), 100, false);
                        if (RitualProgress.resume(self, mnapfixes$job)) {
                            MNapBase.LOGGER.info("ritual search: resumed at {} candidates, {} ticks held",
                                mnapfixes$job.candidates(), mnapfixes$job.steps());
                        }
                    }
                } catch (RuntimeException e) {
                    MNapBase.LOGGER.error("ritual route: MnA (routing failed)", e);
                }
            }
        }
        // HODL THE RITUAL, let the search cook.
        if (mnapfixes$job != null) {
            SearchJob job = mnapfixes$job;
            if (job.status() == SearchJob.Status.RUNNING) {
                if (job.step(SearchJob.TICK_BUDGET_NANOS) == SearchJob.Status.RUNNING) { 
                    if (job.steps() < SearchJob.HOLD_LIMIT_TICKS ) {
                        RitualProgress.save(self, job);
                        RitualVisuals.progress(job.level(), self.blockPosition(), job);
                        ci.cancel();
                        return;
                }
                job.giveUp();
            }
                MNapBase.LOGGER.info("ritual search: {} after {} ticks held, {} ms of work, {} candidates, {} confirmations, longest step {} ms, result={}",
                    job.status(), job.steps(), job.workNanos() / 1_000_000, job.candidates(), job.confirmations(),
                    job.longestStepNanos() / 1_000_000,
                    job.status() == SearchJob.Status.FOUND ? job.result() : "none");
                if (job.status() == SearchJob.Status.FOUND) {
                    RitualVisuals.found(job.level(), self.blockPosition(), job.result());
                } else if (job.status() != SearchJob.Status.FAILED) {
                    RitualVisuals.miss(job.level(), self.blockPosition());
                }
            }
            // Search ended, MnA goes next, hand it off!
            // If it failed, we hand over nothing, then MnA does the locate instead.
            if (job.status() != SearchJob.Status.FAILED) {
                LocateHandoff.offer(job);         
            }
        }
    }

    // MnA's body has been returned--we no longer need this handoff.  Clean it up.
    @Inject(method = "logic_processRitual", at = @At("RETURN"))
    private void mnapfixes$afterProcessRitual(CallbackInfo ci) {
        LocateHandoff.clear();
    }

    // We're looking for the ritual we want.
    private static Holder<Structure> mnapfixes$routeSearch(Ritual self, ServerLevel level) {
        ItemStack link = null;
        for (ItemStack stack : self.getCollectedReagents()) {
            if (stack.getItem() == ItemInit.THAUMATURGIC_LINK.get()) {
                link = stack;
                break;
            }
        }
        if (link == null) {
            MNapBase.LOGGER.info("ritual route: MnA (no link among the reagents)");
            return null;
        }
        ResourceLocation key = ItemInit.THAUMATURGIC_LINK.get().getLocationKey(link);
        if (key == null) {
            MNapBase.LOGGER.info("ritual route: MnA (link has no key)");
            return null;
        }
        Holder<Structure> structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
            .getHolder(ResourceKey.create(Registries.STRUCTURE, key)).orElse(null);
        if (structure == null) {
            MNapBase.LOGGER.info("ritual route: MnA ({} is not a structure)", key);
            return null;
        }
        String refusal = SearchJob.refusal(level, HolderSet.direct(structure));
        if (refusal != null) {
            MNapBase.LOGGER.info("ritual route: MnA ({}), {}", refusal, key);
            return null;
        }
        MNapBase.LOGGER.info("ritual route: engine, {}", key);
        return structure;
    }
    
}
