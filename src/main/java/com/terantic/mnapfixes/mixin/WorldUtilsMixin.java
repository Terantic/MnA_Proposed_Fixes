package com.terantic.mnapfixes.mixin;

import java.util.function.Predicate;

import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.mna.rituals.effects.WorldUtils;
import com.mojang.datafixers.util.Pair;
import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.api.CompassTarget;
import com.terantic.mnapfixes.config.MnapConfig;
import com.terantic.mnapfixes.search.BiomeSearchJob;
import com.terantic.mnapfixes.search.LocateHandoff;
import com.terantic.mnapfixes.search.SearchJob;
import com.terantic.mnapfixes.search.StructureTargets;
import com.terantic.mnapfixes.search.TargetHandoff;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.levelgen.structure.Structure;

// Hook into WorldUtils.locateStructure and locateBiome--this is what MnA uses.
// Three jobs: log one line per call; route the search (a ritual's paced answer is handed
// over; otherwise a structure runs on the engine, this addon's SearchJob, under the unpaced
// cap, or on vanilla when the engine refuses it, and a biome runs MnA's own search); and
// work out the true target behind each result.
@Mixin(value = WorldUtils.class, remap = false)
public abstract class WorldUtilsMixin {

    // We use this to log each call.
    @Inject(method = "locateStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;Z)Lnet/minecraft/core/BlockPos;",
        at = @At("HEAD"))
    private static void mnapfixes$onLocateStructure(ServerLevel level, BlockPos origin, ResourceLocation structureId,
            boolean skipKnown, CallbackInfoReturnable<BlockPos> cir) {
        MNapBase.LOGGER.info("locateStructure: id={} origin={} skipKnown={} dim={}",
            structureId, origin, skipKnown, level.dimension().location());
    }

    // Whatever answered (ritual hand-off, the engine, vanilla), the point MnA returns here is exactly what
    // it passes to setTrackedPosition next.  Work out the true target behind it and leave it in TargetHandoff,
    // where ThaumaturgicCompassMixin's setTrackedPosition hook picks it up.
    @Inject(method = "locateStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;Z)Lnet/minecraft/core/BlockPos;",
        at = @At("RETURN"))
    private static void mnapfixes$structureTarget(ServerLevel level, BlockPos origin, ResourceLocation structureId,
            boolean skipKnown, CallbackInfoReturnable<BlockPos> cir) {
        BlockPos pos = cir.getReturnValue();
        if (pos == null) {
            return;
        }
        Holder<Structure> structure = level.registryAccess().registryOrThrow(Registries.STRUCTURE)
            .getHolder(ResourceKey.create(Registries.STRUCTURE, structureId)).orElse(null);
        if (structure != null) {
            TargetHandoff.offer(level.dimension(), pos, structureId,
                StructureTargets.probeLocated(level, structure, pos));
        }
    }

    // The same for biomes: MnA's point is the target itself, its Y the sample height (approximate).
    @Inject(method = "locateBiome(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/core/BlockPos;",
        at = @At("RETURN"))
    private static void mnapfixes$biomeTarget(ServerLevel level, BlockPos origin, ResourceLocation biomeId,
            CallbackInfoReturnable<BlockPos> cir) {
        BlockPos pos = cir.getReturnValue();
        if (pos != null) {
            TargetHandoff.offer(level.dimension(), pos, biomeId, CompassTarget.biome(pos));
        }
    }

    // This is the router for structures: a ritual's finished search is handed over; any other call runs here
    // and now, on the engine (one step, under the unpaced cap) or, when the engine refuses it, on vanilla.
    @WrapOperation(
        method = "locateStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;Z)Lnet/minecraft/core/BlockPos;",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/world/level/chunk/ChunkGenerator;findNearestMapStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/HolderSet;Lnet/minecraft/core/BlockPos;IZ)Lcom/mojang/datafixers/util/Pair;",
                 remap = true))
    private static Pair<BlockPos, Holder<Structure>> mnapfixes$routeStructure(
            ChunkGenerator generator, ServerLevel level, HolderSet<Structure> structures,
            BlockPos origin, int radius, boolean skipKnown,
            Operation<Pair<BlockPos, Holder<Structure>>> original) {
        // A Ritual of Locating that already searched (paced) hands its answer over: no second search.
        SearchJob handedOff = LocateHandoff.take(level, origin, structures);
        if (handedOff != null) {
            MNapBase.LOGGER.info("locate route: ritual hand-off, {} after {} steps, result={}, presence={}",
                handedOff.status(), handedOff.steps(),
                handedOff.status() == SearchJob.Status.FOUND ? handedOff.result() : "none",
                handedOff.presence());
            return handedOff.status() == SearchJob.Status.FOUND
                ? Pair.of(handedOff.result(), structures.get(0))
                : null;
        }

        String refusal = SearchJob.refusal(level, structures);
        MNapBase.LOGGER.info("locate route: {}, radius {}",
            refusal == null ? "engine" : "vanilla (" + refusal + ")",
            radius);

        if (refusal == null) {
            // Engine run goes here, held to the server config's unpaced cap (search.unpacedCapMs).
            Holder<Structure> structure = structures.get(0);
            // MnA passes the compass's "New Generation Only" flag as skipKnown, so the engine runs it as
            // NEW_ONLY (FootprintCheck's test), not as vanilla's claiming skip-known.
            SearchJob job = new SearchJob(level, structure, SearchJob.soleRandomSpread(level, structure),
                origin, radius, skipKnown ? SearchJob.Mode.NEW_ONLY : SearchJob.Mode.NORMAL);
            long engineStart = System.nanoTime();
            SearchJob.Status status = job.step(MnapConfig.unpacedCapNanos());
            long engineMs = (System.nanoTime() - engineStart) / 1_000_000;

            MNapBase.LOGGER.info("engine: {} in {} ms, {} candidates, {} confirmations, result={}, presence={}, mode={}, {} skipped",
                status == SearchJob.Status.RUNNING ? "CAP REACHED" : status,
                engineMs, job.candidates(), job.confirmations(),
                status == SearchJob.Status.FOUND ? job.result() : "none",
                job.presence(), job.mode(), job.skips().size());
            for (String skip : job.skips()) {
                MNapBase.LOGGER.info("engine: skipped {}", skip);
            }
            return status == SearchJob.Status.FOUND ? Pair.of(job.result(), structure) : null;
        }

        long start = System.nanoTime();
        if (skipKnown) {
            // The engine refused it, so "New Generation Only" stays vanilla's skip-known: that skips structures
            // an earlier search already claimed, not ones already generated.
            MNapBase.LOGGER.info("locate route: refused search stays vanilla skip-known (claims, not a generation test)");
        }
        Pair<BlockPos, Holder<Structure>> result = original.call(generator, level, structures, origin, radius,
            skipKnown);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        MNapBase.LOGGER.info("findNearestMapStructure: {} ms, result={}",
            elapsedMs,
            result == null ? "Not found" : result.getFirst());

        return result;
    }

    // The router for biomes: a ritual's finished search is handed over; any other call runs MnA's own search,
    // timed for the log.
    @WrapOperation(
        method = "locateBiome(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/core/BlockPos;",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/server/level/ServerLevel;findClosestBiome3d(Ljava/util/function/Predicate;Lnet/minecraft/core/BlockPos;III)Lcom/mojang/datafixers/util/Pair;",
                 remap = true))
    private static Pair<BlockPos, Holder<Biome>> mnapfixes$routeBiome(
            ServerLevel level, Predicate<Holder<Biome>> biome, BlockPos origin,
            int radius, int horizontalStep, int verticalStep,
            Operation<Pair<BlockPos, Holder<Biome>>> original,
            @Local(argsOnly = true) ResourceLocation key) {
        // A Ritual of Locating that already searched this biome (paced) hands its answer over; no second search.
        BiomeSearchJob handedOff = LocateHandoff.takeBiome(level, origin, key);
        if (handedOff != null) {
            MNapBase.LOGGER.info("locate route: ritual hand-off (biome), {} after {} steps, result={}",
                handedOff.status(), handedOff.steps(),
                handedOff.status() == SearchJob.Status.FOUND ? handedOff.result() : "none");
            return handedOff.status() == SearchJob.Status.FOUND
                ? Pair.of(handedOff.result(), handedOff.foundBiome())
                : null;
        }

        long start = System.nanoTime();
        Pair<BlockPos, Holder<Biome>> result = original.call(level, biome, origin, radius, horizontalStep,
            verticalStep);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        MNapBase.LOGGER.info("findClosestBiome3d: {} ms, dim={}, origin={}, result={}",
            elapsedMs, level.dimension().location(), origin,
            result == null ? "Not found" : result.getFirst());

        return result;
    }
}
