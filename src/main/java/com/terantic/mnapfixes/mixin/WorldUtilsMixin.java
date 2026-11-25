package com.terantic.mnapfixes.mixin;

import java.util.function.Predicate;

import org.spongepowered.asm.mixin.Unique;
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
import com.terantic.mnapfixes.search.LocateHandoff;
import com.terantic.mnapfixes.search.SearchJob;
import com.terantic.mnapfixes.search.BiomeSearchJob;
import com.terantic.mnapfixes.search.StructureTargets;
import com.terantic.mnapfixes.api.CompassTarget;
import com.terantic.mnapfixes.search.TargetHandoff;
import com.terantic.mnapfixes.search.FootprintProbe;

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
import net.minecraft.world.level.levelgen.structure.StructureCheckResult;

@Mixin(value = WorldUtils.class, remap = false )
public abstract class WorldUtilsMixin {

    // Vanilla's presence answer behind this locateStructure call's result, carried from the wrap to the RETURN
    // probe. Null when vanilla ran the search. Server thread only, and the calls never overlap.
    @Unique
    private static StructureCheckResult mnapfixes$presence;

    @Inject(method = "locateStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;Z)Lnet/minecraft/core/BlockPos;",
        at = @At("HEAD"))

    private static void mnapfixes$onLocateStructure(ServerLevel level, BlockPos origin, ResourceLocation structureId, boolean skipKnown, CallbackInfoReturnable<BlockPos> cir) {

        MNapBase.LOGGER.info("locateStructure: id={} origin={} skipKnown={} dim={}",
            structureId, origin, skipKnown, level.dimension().location());
        mnapfixes$presence = null;

    }

    // Whatever answered (ritual hand-off, Layer 1, vanilla), the point MnA returns here is exactly what
    // it passes to setTrackedPosition next.  Work out the true target behind it and leave it in the slot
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
            FootprintProbe.probeLocated(level, structure, pos, mnapfixes$presence);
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
    

    @WrapOperation(
        method = "locateStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;Z)Lnet/minecraft/core/BlockPos;",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/world/level/chunk/ChunkGenerator;findNearestMapStructure(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/HolderSet;Lnet/minecraft/core/BlockPos;IZ)Lcom/mojang/datafixers/util/Pair;",
                 remap = true))
    private static Pair<BlockPos, Holder<Structure>> mnapfixes$timeLocate(
        ChunkGenerator generator, ServerLevel level, HolderSet<Structure> structures,
        BlockPos origin, int radius, boolean skipKnown,
        Operation<Pair<BlockPos, Holder<Structure>>> original) {
            // A Ritual of Locating that already searched (paced) hands its answer over: no second search.
            SearchJob handedOff = LocateHandoff.take(level, origin, structures);
            if (handedOff != null) {
                MNapBase.LOGGER.info("locate route: ritual hand-off, {} after {} ticks held, result={}, presence={}",
                    handedOff.status(), handedOff.steps(),
                    handedOff.status() == SearchJob.Status.FOUND ? handedOff.result() : "none",
                    handedOff.presence());
                mnapfixes$presence = handedOff.presence();
                return handedOff.status() == SearchJob.Status.FOUND
                    ? Pair.of(handedOff.result(), structures.get(0))
                    : null;
            }

            String refusal = SearchJob.refusal(level, structures);
            MNapBase.LOGGER.info("locate route: {}, radius {}",
                refusal == null ? "engine" : "vanilla (" + refusal + ")",
                radius);

            if (refusal == null) {
                // Engine run goes here.  Guarded by the cap defined in SearchJob currently.
                Holder<Structure> structure = structures.get(0);
                SearchJob job = new SearchJob(level, structure, SearchJob.soleRandomSpread(level, structure),
                    origin, radius, skipKnown ? SearchJob.Mode.NEW_ONLY : SearchJob.Mode.NORMAL);
                long engineStart = System.nanoTime();
                SearchJob.Status status = job.step(SearchJob.SYNC_CAP_NANOS);
                long engineMs = (System.nanoTime() - engineStart) / 1_000_000;

                MNapBase.LOGGER.info("engine: {} in {} ms, {} candidates, {} confirmations, result={}, presence={}, mode={}, {} skipped",
                    status == SearchJob.Status.RUNNING ? "CAP REACHED" : status,
                    engineMs, job.candidates(), job.confirmations(),
                    status == SearchJob.Status.FOUND ? job.result() : "none",
                    job.presence(), job.mode(), job.skips().size());
                for (String skip : job.skips()) {
                    MNapBase.LOGGER.info("engine: skipped {}", skip);
                }

                mnapfixes$presence = job.presence();             
                return status == SearchJob.Status.FOUND ? Pair.of(job.result(), structure) : null;
            }
            
            long start = System.nanoTime();
            if (skipKnown) {
                // N3: a search the engine refuses keeps vanilla's skip-known, which tests claims, not generation.
                MNapBase.LOGGER.info("locate route: N3, refused search stays vanilla skip-known (claims, not a generation test)");
            }
            Pair<BlockPos, Holder<Structure>> result = original.call(generator, level, structures, origin, radius, skipKnown);
            long elapsedMs = (System.nanoTime() - start) / 1_000_000;

            MNapBase.LOGGER.info("findNearestMapStructure: {} ms, result={}",
                elapsedMs,
                result == null ? "Not found" : result.getFirst());

            return result;
        }

    @WrapOperation(
        method = "locateBiome(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/core/BlockPos;Lnet/minecraft/resources/ResourceLocation;)Lnet/minecraft/core/BlockPos;",
        at = @At(value = "INVOKE",
                 target = "Lnet/minecraft/server/level/ServerLevel;findClosestBiome3d(Ljava/util/function/Predicate;Lnet/minecraft/core/BlockPos;III)Lcom/mojang/datafixers/util/Pair;",
                 remap = true))
    private static Pair<BlockPos, Holder<Biome>>mnapfixes$timeBiome(
        ServerLevel level, Predicate<Holder<Biome>> biome, BlockPos origin,
        int radius, int horizontalStep, int verticalStep,
        Operation<Pair<BlockPos, Holder<Biome>>> original,
        @Local(argsOnly = true) ResourceLocation key) {

        // A Ritual of Locating that already searched bhis biome (paced) hands its answer over; no second search.
        BiomeSearchJob handedOff = LocateHandoff.takeBiome(level, origin, key);
        if (handedOff != null) {
            MNapBase.LOGGER.info("locate route: ritual hand-off (biome), {} after {} ticks held, result={}",
                handedOff.status(), handedOff.steps(),
                handedOff.status() == SearchJob.Status.FOUND ? handedOff.result() : "none");
            return handedOff.status() == SearchJob.Status.FOUND
                ? Pair.of(handedOff.result(), handedOff.foundBiome())
                : null;
        }
        
        long start = System.nanoTime();
        Pair<BlockPos, Holder<Biome>> result = original.call(level, biome, origin, radius, horizontalStep, verticalStep);
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;

        MNapBase.LOGGER.info("findClosestBiome3d: {} ms, dim={}, origin={}, result={}",
            elapsedMs, level.dimension().location(), origin,
            result == null ? "Not found" : result.getFirst());
        
        return result;
        }
    
}
