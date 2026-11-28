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
import com.terantic.mnapfixes.config.MnapConfig;
import com.terantic.mnapfixes.search.BiomeSearchJob;
import com.terantic.mnapfixes.search.LocateHandoff;
import com.terantic.mnapfixes.search.PacedSearch;
import com.terantic.mnapfixes.search.RitualProgress;
import com.terantic.mnapfixes.search.SearchJob;
import com.terantic.mnapfixes.search.SearchScheduler;
import com.terantic.mnapfixes.visual.RitualVisuals;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.levelgen.structure.Structure;

// Holds a Ritual of Locating in PROCESSING_RITUAL while its paced search runs,
// then hands the answer to MnA.  It saves progress too, so reloads work!
@Mixin(value = Ritual.class, remap = false)
public abstract class RitualMixin {

    // I need to know if the ritual is actually a Locate one.
    @Shadow
    protected abstract NonNullList<RitualEffect> getHandlers();

    // Don't mind me, just making a per-ritual state here to add.  One at a time.
    // Set on the first processing tick, once this ritual has been checked (and routed, if it's a Ritual of
    // Locating).  Not saved: after a reload the check runs again and RitualProgress resumes the search.
    @Unique
    private boolean mnapfixes$routed;

    // This ritual's paced search; null while MnA does the locate itself.
    @Unique
    private PacedSearch mnapfixes$job;

    // The link's biome ID while a biome search runs; it goes to the hand-off with the job.
    @Unique
    private ResourceLocation mnapfixes$biome;

    // The structure search's give-up limit, copied when the job is built, so a config reload doesn't change
    // the limit of a search already running.
    @Unique
    private int mnapfixes$giveUpSteps;

    // We'll take it from here, MnA--paced search is go.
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
                    mnapfixes$route(self, level);
                } catch (RuntimeException e) {
                    MNapBase.LOGGER.error("ritual route: MnA (routing failed)", e);
                }
            }
        }
        // HODL THE RITUAL, let the search cook.
        if (mnapfixes$job != null) {
            PacedSearch job = mnapfixes$job;
            if (job.status() == SearchJob.Status.RUNNING) {
                // The scheduler steps the search in its turn, at the end of this tick.  Structure searches give
                // up at the copied limit; biome searches run to the edge of their spiral.
                BlockPos pos = self.blockPosition();
                SearchScheduler.ask(job, job instanceof BiomeSearchJob ? Integer.MAX_VALUE : mnapfixes$giveUpSteps,
                    () -> mnapfixes$finished(job, pos));
                if (job instanceof SearchJob structureJob) {
                    RitualProgress.save(self, structureJob);
                } else if (job instanceof BiomeSearchJob biomeJob) {
                    RitualProgress.saveBiome(self, biomeJob, mnapfixes$biome);
                }
                RitualVisuals.progress(job.level(), pos, job);
                ci.cancel();
                return;
            }
            // Search ended, MnA goes next, hand it off!
            // If it failed, we hand over nothing, then MnA does the locate instead.
            if (job.status() != SearchJob.Status.FAILED) {
                if (job instanceof SearchJob structureJob) {
                    LocateHandoff.offer(structureJob);
                } else if (job instanceof BiomeSearchJob biomeJob) {
                    LocateHandoff.offerBiome(biomeJob, mnapfixes$biome);
                }
            }
        }
    }

    // MnA's method has returned, so the hand-off has been taken or wasn't wanted.  Clean it up.
    @Inject(method = "logic_processRitual", at = @At("RETURN"))
    private void mnapfixes$afterProcessRitual(CallbackInfo ci) {
        LocateHandoff.clear();
    }

    // Builds the paced search for this ritual's link, in MnA's order: as a structure first, then as a biome.
    // Leaves the job null when MnA keeps the locate.
    private void mnapfixes$route(Ritual self, ServerLevel level) {
        ResourceLocation key = mnapfixes$linkKey(self);
        if (key == null) {
            return;
        }
        Holder<Structure> structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
            .getHolder(ResourceKey.create(Registries.STRUCTURE, key)).orElse(null);
        if (structure != null) {
            String refusal = SearchJob.refusal(level, HolderSet.direct(structure));
            if (refusal != null) {
                MNapBase.LOGGER.info("ritual route: MnA ({}), {}", refusal, key);
                return;
            }
            MNapBase.LOGGER.info("ritual route: engine, {}", key);
            // We're looking 100 rings deep, not skipping over claimed ones, using MnA's own values.
            SearchJob job = new SearchJob(level, structure, SearchJob.soleRandomSpread(level, structure),
                self.blockPosition(), 100, false);
            if (RitualProgress.resume(self, job)) {
                MNapBase.LOGGER.info("ritual search: resumed at {} candidates, {} steps",
                    job.candidates(), job.steps());
            }
            mnapfixes$giveUpSteps = MnapConfig.structureGiveUpSteps();
            mnapfixes$job = job;
            return;
        }
        // Not a structure: MnA tries the key as a biome next (RitualEffectLocate, bytecode offset 107 in MnA 3.1.11).
        Biome biome = level.registryAccess().registryOrThrow(Registries.BIOME).get(key);
        if (biome == null) {
            MNapBase.LOGGER.info("ritual route: MnA ({} is neither a structure nor a biome)", key);
            return;
        }
        String refusal = BiomeSearchJob.refusal(level);
        if (refusal != null) {
            MNapBase.LOGGER.info("ritual route: MnA ({}), {}", refusal, key);
            return;
        }
        // MnA's own test and values (WorldUtils.locateBiome).
        BiomeSearchJob job = new BiomeSearchJob(level, holder -> holder.isBound() && holder.get().equals(biome),
            self.blockPosition(), 6400, 8, 64);
        if (job.status() != SearchJob.Status.RUNNING) {
            // Nothing to search: this dimension can't generate the biome, and MnA's own search says so at once.
            MNapBase.LOGGER.info("ritual route: MnA ({} can't generate in {})", key, level.dimension().location());
            return;
        }
        MNapBase.LOGGER.info("ritual route: engine, biome {}", key);
        long skipStart = System.nanoTime();
        if (RitualProgress.resumeBiome(self, job, key)) {
            MNapBase.LOGGER.info("ritual search: resumed at {} columns, {} steps ({} ms to skip)",
                job.columns(), job.steps(), (System.nanoTime() - skipStart) / 1_000_000);
        }
        mnapfixes$job = job;
        mnapfixes$biome = key;
    }

    // The location key on this ritual's link, or null when there is no link or no key.
    private static ResourceLocation mnapfixes$linkKey(Ritual self) {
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
        }
        return key;
    }

    // Runs once, in the scheduler, when the ritual's search ends (the ritual hands it to MnA on its next tick).
    private static void mnapfixes$finished(PacedSearch job, BlockPos pos) {
        mnapfixes$logResult(job);
        if (job.status() == SearchJob.Status.FOUND) {
            RitualVisuals.found(job.level(), pos, job.result());
        } else if (job.status() != SearchJob.Status.FAILED) {
            RitualVisuals.miss(job.level(), pos);
        }
    }

    private static void mnapfixes$logResult(PacedSearch job) {
        Object result = job.status() == SearchJob.Status.FOUND ? job.result() : "none";
        if (job instanceof SearchJob structureJob) {
            MNapBase.LOGGER.info("ritual search: {} after {} steps, {} ms of work, {} candidates, {} confirmations, longest step {} ms, result={}",
                structureJob.status(), structureJob.steps(), structureJob.workNanos() / 1_000_000,
                structureJob.candidates(), structureJob.confirmations(),
                structureJob.longestStepNanos() / 1_000_000, result);
        } else if (job instanceof BiomeSearchJob biomeJob) {
            MNapBase.LOGGER.info("ritual search: biome {} after {} steps, {} ms of work, {} columns, longest step {} ms, result={}",
                biomeJob.status(), biomeJob.steps(), biomeJob.workNanos() / 1_000_000, biomeJob.columns(),
                biomeJob.longestStepNanos() / 1_000_000, result);
        }
    }
}
