package com.terantic.mnapfixes.debug;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Stream;

import com.mna.api.items.ITieredItem;
import com.mna.api.recipes.IMARecipe;
import com.mna.items.artifice.ThaumaturgicCompass;
import com.mna.rituals.effects.WorldUtils;
import com.mna.spells.SpellAdjuster;
import com.mna.spells.SpellCaster;
import com.mojang.brigadier.Command;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.datafixers.util.Pair;
import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.api.CompassTargets;
import com.terantic.mnapfixes.config.MnapConfig;
import com.terantic.mnapfixes.mixin.MultiNoiseBiomeSourceAccessor;
import com.terantic.mnapfixes.mixin.SpellCasterAccessor;
import com.terantic.mnapfixes.search.BiomePatchProbe;
import com.terantic.mnapfixes.search.BiomePrecheck;
import com.terantic.mnapfixes.search.BiomeSearchJob;
import com.terantic.mnapfixes.search.CandidateCheck;
import com.terantic.mnapfixes.search.FootprintProbe;
import com.terantic.mnapfixes.search.RegionSnapshot;
import com.terantic.mnapfixes.search.RingIterator;
import com.terantic.mnapfixes.search.SearchJob;
import com.terantic.mnapfixes.search.SearchScheduler;
import com.terantic.mnapfixes.search.TargetHandoff;
import com.terantic.mnapfixes.tier.TierRules;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceKeyArgument;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.QuartPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.visitors.CollectFields;
import net.minecraft.nbt.visitors.FieldSelector;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.CompassItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.BiomeSource;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.biome.MultiNoiseBiomeSource;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.ChunkGeneratorStructureState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.structure.SinglePieceStructure;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.level.levelgen.structure.placement.RandomSpreadStructurePlacement;
import net.minecraft.world.level.levelgen.structure.placement.StructurePlacement;
import net.minecraft.world.level.storage.LevelResource;

import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

// Developer commands under /mnapfixes (op level 2, and only while the server config's debug.commands is on).
// They measure the search engine and check it against vanilla: bench, ringtest, search, searchpaced, parity,
// skipknown, newsearch and locate for structures; biomeparity, biomenew and biomenewparity for biomes; target
// for the true-target API; adjusters and adjusterrace for the spell-adjuster fix, tiers for the tier fix.
@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public class BenchCommand {

    // Builds each subcommand, then registers them all under /mnapfixes.
    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        MNapBase.LOGGER.info("Registering MNapFixes Debug Commands");

        LiteralArgumentBuilder<CommandSourceStack> bench = Commands.literal("bench")
            .then(Commands.argument("structure", ResourceKeyArgument.key(Registries.STRUCTURE))
                .then(Commands.argument("rings", IntegerArgumentType.integer(0, 30))
                    .executes(BenchCommand::run)));

        LiteralArgumentBuilder<CommandSourceStack> ringtest = Commands.literal("ringtest")
            .then(Commands.argument("structure", ResourceKeyArgument.key(Registries.STRUCTURE))
                .then(Commands.argument("rings", IntegerArgumentType.integer(0, 100))
                    .executes(BenchCommand::ringTest)));

        LiteralArgumentBuilder<CommandSourceStack> search = Commands.literal("search")
            .then(Commands.argument("structure", ResourceKeyArgument.key(Registries.STRUCTURE))
                .then(Commands.argument("rings", IntegerArgumentType.integer(0, 100))
                    .then(Commands.argument("budgetMs", IntegerArgumentType.integer(1, 1000))
                        .executes(BenchCommand::search))));

        LiteralArgumentBuilder<CommandSourceStack> searchPaced = Commands.literal("searchpaced")
            .then(Commands.argument("structure", ResourceKeyArgument.key(Registries.STRUCTURE))
                .then(Commands.argument("rings", IntegerArgumentType.integer(0, 100))
                    .then(Commands.argument("budgetMs", IntegerArgumentType.integer(1, 1000))
                        .executes(BenchCommand::searchPaced))));

        LiteralArgumentBuilder<CommandSourceStack> parity = Commands.literal("parity")
            .then(Commands.argument("structure", ResourceKeyArgument.key(Registries.STRUCTURE))
                .then(Commands.argument("rings", IntegerArgumentType.integer(0, 100))
                    .executes(BenchCommand::parity)));

        LiteralArgumentBuilder<CommandSourceStack> skipKnown = Commands.literal("skipknown")
            .then(Commands.argument("structure", ResourceKeyArgument.key(Registries.STRUCTURE))
                .then(Commands.argument("rings", IntegerArgumentType.integer(0, 100))
                    .then(Commands.argument("count", IntegerArgumentType.integer(1, 10))
                        .then(Commands.literal("engine")
                            .executes(ctx -> runSkipKnown(ctx, true)))
                        .then(Commands.literal("vanilla")
                            .executes(ctx -> runSkipKnown(ctx, false))))));

        LiteralArgumentBuilder<CommandSourceStack> adjusters = Commands.literal("adjusters")
            .executes(BenchCommand::adjusters);

        LiteralArgumentBuilder<CommandSourceStack> adjusterRace = Commands.literal("adjusterrace")
            .then(Commands.argument("threads", IntegerArgumentType.integer(2, 32))
                .then(Commands.argument("calls", IntegerArgumentType.integer(1, 100000))
                    .executes(BenchCommand::adjusterRace)));

        LiteralArgumentBuilder<CommandSourceStack> tiers = Commands.literal("tiers")
            .executes(BenchCommand::tiers);

        LiteralArgumentBuilder<CommandSourceStack> biomeParity = Commands.literal("biomeparity")
            .then(Commands.argument("biome", ResourceLocationArgument.id())
                .executes(ctx -> biomeParity(ctx, 6400))
                .then(Commands.argument("radius", IntegerArgumentType.integer(8, 6400))
                    .executes(ctx -> biomeParity(ctx, IntegerArgumentType.getInteger(ctx, "radius")))));

        LiteralArgumentBuilder<CommandSourceStack> target = Commands.literal("target")
            .executes(BenchCommand::target);

        LiteralArgumentBuilder<CommandSourceStack> newSearch = Commands.literal("newsearch")
            .then(Commands.argument("structure", ResourceKeyArgument.key(Registries.STRUCTURE))
                .then(Commands.argument("rings", IntegerArgumentType.integer(0, 100))
                    .executes(BenchCommand::newSearch)));

        LiteralArgumentBuilder<CommandSourceStack> biomeNew = Commands.literal("biomenew")
            .then(Commands.argument("biome", ResourceLocationArgument.id())
                .then(Commands.argument("radius", IntegerArgumentType.integer(8, 6400))
                    .executes(BenchCommand::biomeNew)));

        LiteralArgumentBuilder<CommandSourceStack> biomeNewParity = Commands.literal("biomenewparity")
            .then(Commands.argument("biome", ResourceLocationArgument.id())
                .then(Commands.argument("radius", IntegerArgumentType.integer(8, 6400))
                    .executes(BenchCommand::biomeNewParity)));

        LiteralArgumentBuilder<CommandSourceStack> locate = Commands.literal("locate")
            .then(Commands.argument("structure", ResourceKeyArgument.key(Registries.STRUCTURE))
                .executes(BenchCommand::locate));

        event.getDispatcher().register(Commands.literal("mnapfixes")
            // Op level 2, and only while the server config's debug.commands is on.
            .requires(src -> src.hasPermission(2) && MnapConfig.debugCommandsEnabled())
            .then(bench)
            .then(parity)
            .then(ringtest)
            .then(search)
            .then(searchPaced)
            .then(skipKnown)
            .then(adjusters)
            .then(adjusterRace)
            .then(tiers)
            .then(biomeParity)
            .then(target)
            .then(newSearch)
            .then(biomeNew)
            .then(biomeNewParity)
            .then(locate));
    }

    // The fixed heights the bench tries a biome sample at (the log's "A"); BiomePrecheck uses the top one.
    private static final int[] SAMPLE_YS = { 63, 128, 192, 256, 316 };

    // One bench run's counters, filled in by checkCandidate, and the checkers it shares: snapshot, precheck, and
    // pipeline (the real CandidateCheck, the log's "pipeline").
    private static class Tally {
        long biomeNanos;
        int biomeSamples;
        int[] aRejects = new int[SAMPLE_YS.length];
        int[] aFalseRejects = new int[SAMPLE_YS.length];
        int aAllRejects;
        int aAllFalseRejects;
        int bRejects;
        int bFalseRejects;
        int candidates;
        int vanillaAccepted;
        long vanillaNanos;
        long columnNanos;
        long scanNanos;
        int savedChunks;
        long regionNanos;
        int regionsWithData;
        RegionSnapshot snapshot;
        long snapshotNanos;
        int snapshotMismatches;
        BiomePrecheck precheck;
        int precheckRejects;
        int precheckFalseRejects;
        CandidateCheck pipeline;
        int[] results = new int[CandidateCheck.Result.values().length];
        long pipelineNanos;
        int pipelineFalseRejects;
    }

    // One candidate's vanilla verdict, and the surface height at its middle column.
    private record Check(boolean accepted, int height) {}

    // /mnapfixes bench <structure> <rings>: every candidate in the rings, judged by vanilla's own generation test
    // and by each shortcut, to count each shortcut's rejects and false rejects (where it says no and vanilla
    // says yes).  Logs the detail and the totals; one summary line goes to chat.
    private static int run(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Holder.Reference<Structure> structure = ResourceKeyArgument.getStructure(ctx, "structure");
        int rings = IntegerArgumentType.getInteger(ctx, "rings");
        BlockPos origin = BlockPos.containing(ctx.getSource().getPosition());

        MNapBase.LOGGER.info("bench: structure={} rings={} origin={}", structure.key().location(), rings, origin);

        ServerLevel level = ctx.getSource().getLevel();
        ChunkGeneratorStructureState state = level.getChunkSource().getGeneratorState();
        List<StructurePlacement> placements = state.getPlacementsForStructure(structure);

        MNapBase.LOGGER.info("bench: {} placement(s)", placements.size());
        Tally tally = new Tally();
        long snapStart = System.nanoTime();
        tally.snapshot = new RegionSnapshot(level);
        MNapBase.LOGGER.info("bench: region snapshot: {} regions with data, built {} us",
            tally.snapshot.size(), (System.nanoTime() - snapStart) / 1000);

        long precheckStart = System.nanoTime();
        tally.precheck = new BiomePrecheck(level, structure.value());
        MNapBase.LOGGER.info("bench: biome pre-check {}: {} (built {} us)", tally.precheck.applies() ? "on" : "off",
            tally.precheck.reason(), (System.nanoTime() - precheckStart) / 1000);

        BiomeSource source = level.getChunkSource().getGenerator().getBiomeSource();
        if (source instanceof MultiNoiseBiomeSource multiNoise) {
            Climate.ParameterList<Holder<Biome>> parameters = ((MultiNoiseBiomeSourceAccessor) multiNoise)
                .mnapfixes$parameters();
            Map<Climate.Parameter, int[]> depths = new LinkedHashMap<>();
            for (Pair<Climate.ParameterPoint, Holder<Biome>> entry : parameters.values()) {
                int[] counts = depths.computeIfAbsent(entry.getFirst().depth(), d -> new int[2]);
                counts[0]++;
                if (structure.value().biomes().contains(entry.getSecond())) {
                    counts[1]++;
                }
            }
            MNapBase.LOGGER.info("bench: biome table: {} entries, {} depth ranges",
                parameters.values().size(), depths.size());
            depths.forEach((depth, counts) -> MNapBase.LOGGER.info(
                "bench:    depth [{}, {}]: {} entries, {} for this structure",
                Climate.unquantizeCoord(depth.min()), Climate.unquantizeCoord(depth.max()),
                counts[0], counts[1]));
        } else {
            MNapBase.LOGGER.info("bench: biome source {} is not climate-based", source.getClass().getSimpleName());
        }

        for (StructurePlacement placement : placements) {
            if (placement instanceof RandomSpreadStructurePlacement spread) {
                MNapBase.LOGGER.info("bench:   {} spacing={} separation={} spread={}",
                    placement.getClass().getSimpleName(), spread.spacing(), spread.separation(),
                    spread.spreadType());
                walkRings(level, structure.value(), spread, state.getLevelSeed(), origin, rings, tally);
            } else {
                MNapBase.LOGGER.info("bench:    {} (not random spread; the bench skips it)",
                    placement.getClass().getSimpleName());
            }
        }
        long avgMicros = tally.candidates == 0 ? 0 : tally.vanillaNanos / 1000 / tally.candidates;
        MNapBase.LOGGER.info("bench: {} candidates, vanilla accepted {}, vanilla check total {} ms, avg {} us",
            tally.candidates, tally.vanillaAccepted, tally.vanillaNanos / 1_000_000, avgMicros);
        long columnAvgMicros = tally.candidates == 0 ? 0 : tally.columnNanos / 1000 / tally.candidates;
        MNapBase.LOGGER.info("bench: height column avg {} us", columnAvgMicros);

        long biomeAvgNanos = tally.biomeSamples == 0 ? 0 : tally.biomeNanos / tally.biomeSamples;
        MNapBase.LOGGER.info("bench: biome sample avg {} ns ({} samples)", biomeAvgNanos, tally.biomeSamples);

        long scanAvgMicros = tally.candidates == 0 ? 0 : tally.scanNanos / 1000 / tally.candidates;
        long regionAvgNanos = tally.candidates == 0 ? 0 : tally.regionNanos / tally.candidates;
        MNapBase.LOGGER.info(
            "bench: saved-data scan avg {} us ({} with data), region file check avg {} us ({} with data)",
            scanAvgMicros, tally.savedChunks, regionAvgNanos, tally.regionsWithData);

        long snapshotAvgNanos = tally.candidates == 0 ? 0 : tally.snapshotNanos / tally.candidates;
        MNapBase.LOGGER.info("bench: snapshot lookup avg {} ns, mismatches with the file check {}",
            snapshotAvgNanos, tally.snapshotMismatches);

        for (int i = 0; i < SAMPLE_YS.length; i++) {
            MNapBase.LOGGER.info("bench: A @ Y={}: rejected {}, false rejects {}",
                SAMPLE_YS[i], tally.aRejects[i], tally.aFalseRejects[i]);
        }
        MNapBase.LOGGER.info("bench: A @ all five (reject only if none match): rejected {}, false rejects {}",
            tally.aAllRejects, tally.aAllFalseRejects);

        MNapBase.LOGGER.info("bench: pre-check rejected {}, false rejects {}",
            tally.precheckRejects, tally.precheckFalseRejects);

        MNapBase.LOGGER.info("bench: pipeline total {} ms, false rejects {}",
            tally.pipelineNanos / 1_000_000, tally.pipelineFalseRejects);
        MNapBase.LOGGER.info("bench: pipeline results {} = {}",
            Arrays.toString(CandidateCheck.Result.values()), Arrays.toString(tally.results));

        if (structure.value() instanceof SinglePieceStructure) {
            MNapBase.LOGGER.info("bench: B (middle column first): rejected {}, false rejects {}",
                tally.bRejects, tally.bFalseRejects);
        } else {
            MNapBase.LOGGER.info("bench: B: n/a (not a single-piece structure)");
        }

        String bText = structure.value() instanceof SinglePieceStructure
            ? String.valueOf(tally.bFalseRejects)
            : "n/a";
        ctx.getSource().sendSuccess(() -> Component.literal(
            "bench " + structure.key().location() + ", " + rings + " rings: "
                + tally.candidates + " candidates, " + tally.vanillaAccepted + " accepted | column "
                + columnAvgMicros + " us, biome " + biomeAvgNanos + " ns | A false rejects at Y "
                + Arrays.toString(SAMPLE_YS) + ": " + Arrays.toString(tally.aFalseRejects)
                + " | B false rejects: " + bText),
            false);

        return Command.SINGLE_SUCCESS;
    }

    // The rings in RingIterator's order, each candidate checked; the count per ring is logged against 8 x ring.
    private static void walkRings(ServerLevel level, Structure structure, RandomSpreadStructurePlacement spread,
            long levelSeed, BlockPos origin, int rings, Tally tally) {
        tally.pipeline = new CandidateCheck(level, structure, spread, tally.snapshot, tally.precheck, false);

        int[] perRing = new int[rings + 1];
        int total = 0;

        RingIterator iterator = new RingIterator(spread, levelSeed, origin, rings);
        while (iterator.hasNext()) {
            RingIterator.Candidate candidate = iterator.next();
            ChunkPos chunk = candidate.chunk();
            perRing[candidate.ring()]++;
            total++;
            Check check = checkCandidate(level, structure, chunk, tally);
            if (rings <= 3) {
                MNapBase.LOGGER.info("bench:    ring {} #{} chunk {} = block ({}, {}) accepted={} h={}",
                    candidate.ring(), candidate.indexInRing(), chunk, chunk.getMinBlockX(), chunk.getMinBlockZ(),
                    check.accepted(), check.height());
            }
        }

        for (int ring = 0; ring <= rings; ring++) {
            MNapBase.LOGGER.info("bench:    ring {}: {} candidates (expected {})", ring, perRing[ring],
                ring == 0 ? 1 : 8 * ring);
        }
        MNapBase.LOGGER.info("bench:    total {} candidates (expected {})", total, (2 * rings + 1) * (2 * rings + 1));
    }

    // Every measurement for one candidate: vanilla's generation test, the middle column's surface height, the
    // biome at each SAMPLE_YS height, the real BiomePrecheck and CandidateCheck, the biome at the surface itself
    // (the log's "B", single-piece structures only), and the region-file and saved-data reads.
    private static Check checkCandidate(ServerLevel level, Structure structure, ChunkPos chunk, Tally tally) {
        ChunkGenerator generator = level.getChunkSource().getGenerator();
        RandomState randomState = level.getChunkSource().randomState();
        Structure.GenerationContext context = new Structure.GenerationContext(
            level.registryAccess(),
            generator,
            generator.getBiomeSource(),
            randomState,
            level.getStructureManager(),
            level.getSeed(),
            chunk,
            level,
            structure.biomes()::contains);

        long start = System.nanoTime();
        boolean accepted = structure.findValidGenerationPoint(context).isPresent();
        tally.vanillaNanos += System.nanoTime() - start;

        start = System.nanoTime();
        int h = generator.getFirstOccupiedHeight(chunk.getMiddleBlockX(), chunk.getMiddleBlockZ(),
            Heightmap.Types.WORLD_SURFACE_WG, level, randomState);
        tally.columnNanos += System.nanoTime() - start;

        BiomeSource biomeSource = generator.getBiomeSource();
        Climate.Sampler sampler = randomState.sampler();
        int quartX = QuartPos.fromBlock(chunk.getMiddleBlockX());
        int quartZ = QuartPos.fromBlock(chunk.getMiddleBlockZ());

        boolean anyMatch = false;
        for (int i = 0; i < SAMPLE_YS.length; i++) {
            start = System.nanoTime();
            Holder<Biome> biome = biomeSource.getNoiseBiome(quartX, QuartPos.fromBlock(SAMPLE_YS[i]), quartZ, sampler);
            tally.biomeNanos += System.nanoTime() - start;
            tally.biomeSamples++;

            if (structure.biomes().contains(biome)) {
                anyMatch = true;
            } else {
                tally.aRejects[i]++;
                if (accepted) {
                    tally.aFalseRejects[i]++;
                    MNapBase.LOGGER.info("bench:    A false reject at Y={}: chunk {} h={} biome={}",
                        SAMPLE_YS[i], chunk, h, biome.unwrapKey().orElse(null));
                }
            }
        }

        if (!anyMatch) {
            tally.aAllRejects++;
            if (accepted) {
                tally.aAllFalseRejects++;
            }
        }

        if (tally.precheck.applies() && tally.precheck.rejects(chunk)) {
            tally.precheckRejects++;
            if (accepted) {
                tally.precheckFalseRejects++;
                MNapBase.LOGGER.info("bench:    pre-check false reject: chunk {}", chunk);
            }
        }

        start = System.nanoTime();
        CandidateCheck.Result result = tally.pipeline.check(chunk);
        tally.pipelineNanos += System.nanoTime() - start;
        tally.results[result.ordinal()]++;
        if (result == CandidateCheck.Result.REJECTED_BY_BIOME && accepted) {
            tally.pipelineFalseRejects++;
            MNapBase.LOGGER.info("bench:     pipeline false reject: chunk {}", chunk);
        }
        if (result == CandidateCheck.Result.FOUND || result == CandidateCheck.Result.NEEDS_CHUNK) {
            MNapBase.LOGGER.info("bench:    pipeline {}: chunk {}", result, chunk);
        }

        if (structure instanceof SinglePieceStructure) {
            Holder<Biome> exact = biomeSource.getNoiseBiome(quartX, QuartPos.fromBlock(h), quartZ, sampler);
            if (!structure.biomes().contains(exact)) {
                tally.bRejects++;
                if (accepted) {
                    tally.bFalseRejects++;
                    MNapBase.LOGGER.info("bench:    B false reject: chunk {} h={} biome={}",
                        chunk, h, exact.unwrapKey().orElse(null));
                }
            }
        }

        Path regionDir = DimensionType.getStorageFolder(level.dimension(),
            level.getServer().getWorldPath(LevelResource.ROOT)).resolve("region");
        Path regionFile = regionDir.resolve("r." + chunk.getRegionX() + "." + chunk.getRegionZ() + ".mca");
        start = System.nanoTime();
        boolean regionHasData = regionFile.toFile().length() > 0;
        tally.regionNanos += System.nanoTime() - start;
        if (regionHasData) {
            start = System.nanoTime();
            boolean inSnapshot = tally.snapshot.mayHaveSavedData(chunk);
            tally.snapshotNanos += System.nanoTime() - start;
            if (inSnapshot != regionHasData) {
                tally.snapshotMismatches++;
                MNapBase.LOGGER.info("bench:    snapshot mismatch: chunk {} file check={} snapshot={}",
                    chunk, regionHasData, inSnapshot);
            }
            tally.regionsWithData++;
        }

        CollectFields fields = new CollectFields(
            new FieldSelector(IntTag.TYPE, "DataVersion"),
            new FieldSelector("Level", "Structures", CompoundTag.TYPE, "Starts"),
            new FieldSelector("structures", CompoundTag.TYPE, "starts"));
        start = System.nanoTime();
        level.getChunkSource().chunkScanner().scanChunk(chunk, fields).join();
        tally.scanNanos += System.nanoTime() - start;
        if (fields.getResult() instanceof CompoundTag) {
            tally.savedChunks++;
            MNapBase.LOGGER.info("bench:    saved data: chunk {} regionHasData={}", chunk, regionHasData);
        }

        tally.candidates++;
        if (accepted) {
            tally.vanillaAccepted++;
        }
        return new Check(accepted, h);
    }

    // /mnapfixes adjusters: how many spell adjusters MnA has registered.
    private static int adjusters(CommandContext<CommandSourceStack> ctx) {
        int size = SpellCasterAccessor.mnapfixes$getAdjusters().size();
        String message = "adjusters: " + size + " registered";
        MNapBase.LOGGER.info(message);
        ctx.getSource().sendSuccess(() -> Component.literal(message), false);
        return Command.SINGLE_SUCCESS;
    }

    // /mnapfixes tiers: the held MnA item's tier as MnA resolves it, as TierRules resolves it, and as cached,
    // plus every recipe that makes the item.
    private static int tiers(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ServerPlayer player = ctx.getSource().getPlayerOrException();
        ServerLevel level = ctx.getSource().getLevel();
        ItemStack stack = player.getMainHandItem();
        ResourceLocation itemId = ForgeRegistries.ITEMS.getKey(stack.getItem());

        if (!(stack.getItem() instanceof ITieredItem<?> tiered)) {
            ctx.getSource().sendFailure(Component.literal("tiers: " + itemId + " is not an MnA tiered item"));
            return 0;
        }

        int mnaAnswer = tiered.resolveTier(level, stack);
        int fixedAnswer = TierRules.resolve(level, stack);
        RegistryAccess access = level.registryAccess();
        int count = 0;
        for (Recipe<?> recipe : level.getRecipeManager().getRecipes()) {
            ItemStack result = recipe.getResultItem(access);
            if (result == null || result.getItem() != stack.getItem()) {
                continue;
            }
            count++;
            ResourceLocation serializerId = ForgeRegistries.RECIPE_SERIALIZERS.getKey(recipe.getSerializer());
            ResourceLocation typeId = ForgeRegistries.RECIPE_TYPES.getKey(recipe.getType());
            String tier = (recipe instanceof IMARecipe maRecipe) ? String.valueOf(maRecipe.getTier()) : "-";
            MNapBase.LOGGER.info("tiers:   " + recipe.getId() + " serializer=" + serializerId + " type=" + typeId
                + " tier=" + tier);
        }

        String message = "tiers: " + itemId + " MnA resolves " + mnaAnswer + ", fixed " + fixedAnswer + ", cached "
            + tiered.getCachedTier() + ", " + count + " recipes";
        MNapBase.LOGGER.info(message);
        ctx.getSource().sendSuccess(() -> Component.literal(message), false);
        return Command.SINGLE_SUCCESS;
    }

    // /mnapfixes target: the held compass's MnA point and the true target behind it, read with CompassTargets as
    // another mod would.
    private static int target(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        ItemStack stack = ctx.getSource().getPlayerOrException().getMainHandItem();
        if (!(stack.getItem() instanceof ThaumaturgicCompass)) {
            ctx.getSource().sendFailure(Component.literal("target: hold a Thaumaturgic or Traveller's Compass"));
            return 0;
        }
        GlobalPos point = stack.hasTag() ? CompassItem.getLodestonePosition(stack.getTag()) : null;
        String message = "target: " + ThaumaturgicCompass.getTrackedID(stack)
            + ", MnA point "
            + (point == null ? "none" : point.pos().toShortString() + " in " + point.dimension().location())
            + ", target " + CompassTargets.get(stack)
                .map(found -> found.yQuality() + " " + found.pos().toShortString() + " (" + found.source() + ")")
                .orElse("none");
        MNapBase.LOGGER.info(message);
        ctx.getSource().sendSuccess(() -> Component.literal(message), false);
        return Command.SINGLE_SUCCESS;
    }

    // /mnapfixes adjusterrace <threads> <calls>: registers adjusters from many threads at once, as mods can at
    // startup, and counts the exceptions and lost adds.  The test entries are removed afterwards.
    private static int adjusterRace(CommandContext<CommandSourceStack> ctx) {
        int threads = IntegerArgumentType.getInteger(ctx, "threads");
        int calls = IntegerArgumentType.getInteger(ctx, "calls");
        ArrayList<SpellAdjuster> list = SpellCasterAccessor.mnapfixes$getAdjusters();
        int before = list.size();

        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger outOfBounds = new AtomicInteger();
        AtomicInteger otherErrors = new AtomicInteger();
        Thread[] workers = new Thread[threads];

        for (int t = 0; t < threads; t++) {
            workers[t] = new Thread(() -> {
                try {
                    go.await();
                } catch (InterruptedException e) {
                    return;
                }
                for (int i = 0; i < calls; i++) {
                    try {
                        if (i % 2 == 0) {
                            SpellCaster.registerAdjuster(c -> false, c -> {});
                        } else {
                            SpellCaster.registerAdjuster(c -> false, (spell, caster) -> {});
                        }
                    } catch (ArrayIndexOutOfBoundsException e) {
                        outOfBounds.incrementAndGet();
                    } catch (RuntimeException e) {
                        otherErrors.incrementAndGet();
                    }
                }
            }, "adjusterrace-" + t);
            workers[t].start();
        }

        long start = System.nanoTime();
        go.countDown();
        try {
            for (Thread worker : workers) {
                worker.join();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        long ms = (System.nanoTime() - start) / 1_000_000;

        int after = list.size();
        int lost = before + threads * calls - after;
        SpellCasterAccessor.mnapfixes$setAdjusters(new ArrayList<>(list.subList(0, before)));

        String message = "adjusterrace: " + threads + " threads x " + calls + " calls in " + ms + " ms: "
            + outOfBounds.get() + " out-of-bounds, " + otherErrors.get() + " other errors, "
            + lost + " lost adds (size " + before + " -> " + after + "); test entries removed";
        MNapBase.LOGGER.info(message);
        ctx.getSource().sendSuccess(() -> Component.literal(message), false);
        return Command.SINGLE_SUCCESS;
    }

    // /mnapfixes ringtest <structure> <rings>: RingIterator against vanilla's ring loops, candidate by candidate.
    private static int ringTest(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Holder.Reference<Structure> structure = ResourceKeyArgument.getStructure(ctx, "structure");
        int rings = IntegerArgumentType.getInteger(ctx, "rings");
        BlockPos origin = BlockPos.containing(ctx.getSource().getPosition());
        ChunkGeneratorStructureState state = ctx.getSource().getLevel().getChunkSource().getGeneratorState();

        long start = System.nanoTime();
        String result = "no random-spread placement";
        for (StructurePlacement placement : state.getPlacementsForStructure(structure)) {
            if (placement instanceof RandomSpreadStructurePlacement spread) {
                result = compareRings(spread, state.getLevelSeed(), origin, rings);
            }
        }
        long ms = (System.nanoTime() - start) / 1_000_000;

        String message = "ringtest " + structure.key().location() + ", " + rings + " rings from "
            + origin.toShortString() + ": " + result + " (" + ms + " ms)";
        MNapBase.LOGGER.info(message);
        ctx.getSource().sendSuccess(() -> Component.literal(message), false);
        return Command.SINGLE_SUCCESS;
    }

    // Vanilla's two ring loops (ChunkGenerator.getNearestGeneratedStructure) written out, next to RingIterator:
    // the first mismatch, or the count when all match.
    private static String compareRings(RandomSpreadStructurePlacement spread, long seed, BlockPos origin, int rings) {
        int originChunkX = SectionPos.blockToSectionCoord(origin.getX());
        int originChunkZ = SectionPos.blockToSectionCoord(origin.getZ());
        int spacing = spread.spacing();
        RingIterator iterator = new RingIterator(spread, seed, origin, rings);
        int count = 0;

        for (int ring = 0; ring <= rings; ring++) {
            int inRing = 0;
            for (int dx = -ring; dx <= ring; dx++) {
                boolean edgeX = dx == -ring || dx == ring;
                for (int dz = -ring; dz <= ring; dz++) {
                    boolean edgeZ = dz == -ring || dz == ring;
                    if (edgeX || edgeZ) {
                        ChunkPos expected = spread.getPotentialStructureChunk(
                            seed, originChunkX + spacing * dx, originChunkZ + spacing * dz);
                        inRing++;
                        count++;
                        if (!iterator.hasNext()) {
                            return "MISMATCH at candidate " + count + ": iterator ended early";
                        }
                        RingIterator.Candidate actual = iterator.next();
                        if (!actual.chunk().equals(expected) || actual.ring() != ring
                                || actual.indexInRing() != inRing) {
                            return "MISMATCH at candidate " + count + ": expected ring " + ring + " #" + inRing
                                + " " + expected + ", iterator gave ring " + actual.ring() + " #"
                                + actual.indexInRing() + " " + actual.chunk();
                        }
                    }
                }
            }
        }
        if (iterator.hasNext()) {
            return "MISMATCH: iterator has candidates left after " + count;
        }
        return count + " candidates, all match";
    }

    // /mnapfixes search <structure> <rings> <budgetMs>: a SearchJob run to its end at once, one budget-sized step
    // after another; reports the steps and the longest one.
    private static int search(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Holder.Reference<Structure> structure = ResourceKeyArgument.getStructure(ctx, "structure");
        int rings = IntegerArgumentType.getInteger(ctx, "rings");
        int budgetMs = IntegerArgumentType.getInteger(ctx, "budgetMs");
        BlockPos origin = BlockPos.containing(ctx.getSource().getPosition());
        ServerLevel level = ctx.getSource().getLevel();

        RandomSpreadStructurePlacement placement = SearchJob.soleRandomSpread(level, structure);
        if (placement == null) {
            ctx.getSource().sendFailure(Component.literal("search: " + structure.key().location()
                + " is not a single random-spread placement; vanilla handles it"));
            return 0;
        }

        long start = System.nanoTime();
        SearchJob job = new SearchJob(level, structure, placement, origin, rings, false);
        long setupMs = (System.nanoTime() - start) / 1_000_000;
        int steps = 0;
        long longestNanos = 0;
        SearchJob.Status status;
        do {
            long stepStart = System.nanoTime();
            status = job.step(budgetMs * 1_000_000L);
            longestNanos = Math.max(longestNanos, System.nanoTime() - stepStart);
            steps++;
        } while (status == SearchJob.Status.RUNNING);
        long totalMs = (System.nanoTime() - start) / 1_000_000;

        String found = status == SearchJob.Status.FOUND ? " at " + job.result().toShortString() : "";
        String summary = "search " + structure.key().location() + " from " + origin.toShortString() + ", "
            + rings + " rings, budget " + budgetMs + " ms: " + status + found
            + " | " + job.candidates() + " candidates, " + job.confirmations() + " confirmations ("
            + job.confirmNanos() / 1_000_000 + " ms) | " + steps + " steps, longest "
            + longestNanos / 1_000_000 + " ms | setup " + setupMs + " ms, total " + totalMs + " ms";
        MNapBase.LOGGER.info("bench: {}", summary);
        ctx.getSource().sendSuccess(() -> Component.literal(summary), false);
        return Command.SINGLE_SUCCESS;
    }

    // /mnapfixes searchpaced <structure> <rings> <budgetMs>: the same job stepped by SearchScheduler, at most one
    // step per tick; reports when it ends.
    private static int searchPaced(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Holder.Reference<Structure> structure = ResourceKeyArgument.getStructure(ctx, "structure");
        int rings = IntegerArgumentType.getInteger(ctx, "rings");
        int budgetMs = IntegerArgumentType.getInteger(ctx, "budgetMs");
        CommandSourceStack source = ctx.getSource();
        BlockPos origin = BlockPos.containing(source.getPosition());
        ServerLevel level = source.getLevel();

        RandomSpreadStructurePlacement placement = SearchJob.soleRandomSpread(level, structure);
        if (placement == null) {
            source.sendFailure(Component.literal("searchpaced: " + structure.key().location()
                + " is not a single random-spread placement; vanilla handles it"));
            return 0;
        }

        String name = "paced search " + structure.key().location() + " from " + origin.toShortString() + ", "
            + rings + " rings, budget " + budgetMs + " ms";
        long startNanos = System.nanoTime();
        int startTick = level.getServer().getTickCount();
        SearchJob job = new SearchJob(level, structure, placement, origin, rings, false);
        SearchScheduler.start(job, () -> budgetMs * 1_000_000L, done -> {
            int ticks = level.getServer().getTickCount() - startTick;
            long wallMs = (System.nanoTime() - startNanos) / 1_000_000;
            String found = done.status() == SearchJob.Status.FOUND ? " at " + done.result().toShortString() : "";
            String summary = name + ": " + done.status() + found
                + " | " + done.candidates() + " candidates, " + done.confirmations() + " confirmations | "
                + done.steps() + " steps over " + ticks + " ticks, longest "
                + done.longestStepNanos() / 1_000_000 + " ms | work " + done.workNanos() / 1_000_000
                + " ms, wall " + wallMs + " ms";
            MNapBase.LOGGER.info("bench: {}", summary);
            source.sendSuccess(() -> Component.literal(summary), false);
        });
        MNapBase.LOGGER.info("bench: {} started", name);
        source.sendSuccess(() -> Component.literal(name + ": started"), false);
        return Command.SINGLE_SUCCESS;
    }

    // /mnapfixes locate <structure>: MnA's own structure locate, called the way another mod would (unpaced, from
    // where you stand, MnA's 100 rings).  WorldUtilsMixin runs it on the engine at once, held to the server
    // config's search.unpacedCapMs.
    private static int locate(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Holder.Reference<Structure> structure = ResourceKeyArgument.getStructure(ctx, "structure");
        CommandSourceStack source = ctx.getSource();
        BlockPos origin = BlockPos.containing(source.getPosition());
        long start = System.nanoTime();
        BlockPos found = WorldUtils.locateStructure(source.getLevel(), origin, structure.key().location(), false);
        long ms = (System.nanoTime() - start) / 1_000_000;
        // No compass takes the target worked out for this result; empty the slot so it can't linger.
        TargetHandoff.clear();
        String summary = "locate " + structure.key().location() + " from " + origin.toShortString() + ": "
            + (found == null ? "none" : found.toShortString()) + " in " + ms + " ms";
        MNapBase.LOGGER.info("bench: {}", summary);
        source.sendSuccess(() -> Component.literal(summary), false);
        return Command.SINGLE_SUCCESS;
    }

    // newsearch prints at most this many skips in chat; the log gets all of them.
    private static final int NEWSEARCH_CHAT_SKIPS = 10;

    // /mnapfixes newsearch <structure> <rings>: a "New Generation Only" structure search, paced like the compass
    // (the server config's tick budget and give-up limit).  Prints the result and each structure skipped as not
    // new with the reason (chat shows the first NEWSEARCH_CHAT_SKIPS), then logs FootprintProbe's read of it.
    private static int newSearch(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Holder.Reference<Structure> structure = ResourceKeyArgument.getStructure(ctx, "structure");
        int rings = IntegerArgumentType.getInteger(ctx, "rings");
        CommandSourceStack source = ctx.getSource();
        BlockPos origin = BlockPos.containing(source.getPosition());
        ServerLevel level = source.getLevel();
        String name = "newsearch " + structure.key().location() + " from " + origin.toShortString() + ", "
            + rings + " rings";

        RandomSpreadStructurePlacement placement = SearchJob.soleRandomSpread(level, structure);
        if (placement == null) {
            source.sendFailure(Component.literal(name + ": not a single random-spread placement; vanilla handles it"));
            return 0;
        }

        int startTick = level.getServer().getTickCount();
        SearchJob job = new SearchJob(level, structure, placement, origin, rings, SearchJob.Mode.NEW_ONLY);
        SearchScheduler.start(job, MnapConfig::tickBudgetNanos, MnapConfig.structureGiveUpSteps(), done -> {
            int ticks = level.getServer().getTickCount() - startTick;
            List<String> skips = done.skips();
            String found = done.status() == SearchJob.Status.FOUND
                ? " at " + done.result().toShortString() + " (" + done.presence() + ")" : "";
            String summary = name + ": " + done.status() + found
                + " | " + done.candidates() + " candidates, " + done.confirmations() + " confirmations ("
                + done.confirmNanos() / 1_000_000 + " ms) | " + done.footprintChecks() + " footprint checks ("
                + done.footprintNanos() / 1_000 + " us), " + skips.size() + " skipped | "
                + ticks + " ticks, work " + done.workNanos() / 1_000_000 + " ms, longest step "
                + done.longestStepNanos() / 1_000_000 + " ms";
            MNapBase.LOGGER.info("bench: {}", summary);
            source.sendSuccess(() -> Component.literal(summary), false);
            for (int i = 0; i < skips.size(); i++) {
                String skip = skips.get(i);
                MNapBase.LOGGER.info("bench: newsearch skipped {}", skip);
                if (i < NEWSEARCH_CHAT_SKIPS) {
                    source.sendSuccess(() -> Component.literal("  skipped " + skip), false);
                }
            }
            if (skips.size() > NEWSEARCH_CHAT_SKIPS) {
                int more = skips.size() - NEWSEARCH_CHAT_SKIPS;
                source.sendSuccess(() -> Component.literal("  ... " + more + " more skips in the log"), false);
            }
            if (done.status() == SearchJob.Status.FOUND) {
                FootprintProbe.probe(level, structure, done.resultChunk(), done.presence());
            }
        });
        MNapBase.LOGGER.info("bench: {} started", name);
        source.sendSuccess(() -> Component.literal(name + ": started"), false);
        return Command.SINGLE_SUCCESS;
    }

    // /mnapfixes parity <structure> <rings>: the engine's answer and vanilla's findNearestMapStructure from the
    // same spot, MATCH or MISMATCH, with the region files each one created.
    private static int parity(CommandContext<CommandSourceStack> ctx) throws CommandSyntaxException {
        Holder.Reference<Structure> structure = ResourceKeyArgument.getStructure(ctx, "structure");
        int rings = IntegerArgumentType.getInteger(ctx, "rings");
        CommandSourceStack source = ctx.getSource();
        BlockPos origin = BlockPos.containing(source.getPosition());
        ServerLevel level = source.getLevel();
        String name = "parity " + structure.key().location() + " from " + origin.toShortString() + ", " + rings
            + " rings";

        RandomSpreadStructurePlacement placement = SearchJob.soleRandomSpread(level, structure);
        if (placement == null) {
            source.sendFailure(Component.literal(name + ": not a single random-spread placement; vanilla handles it"));
            return 0;
        }

        // Engine first, so the engine is the one that loads unconfirmed candidates to STRUCTURE_STARTS; vanilla
        // then checks its answer.
        int filesBefore = countRegionFiles(level);
        long start = System.nanoTime();
        SearchJob job = new SearchJob(level, structure, placement, origin, rings, false);
        SearchJob.Status status;
        do {
            status = job.step(50_000_000L);
        } while (status == SearchJob.Status.RUNNING);
        long engineMs = (System.nanoTime() - start) / 1_000_000;
        int engineFiles = countRegionFiles(level) - filesBefore;
        BlockPos engine = status == SearchJob.Status.FOUND ? job.result() : null;

        start = System.nanoTime();
        Pair<BlockPos, Holder<Structure>> found = level.getChunkSource().getGenerator()
            .findNearestMapStructure(level, HolderSet.direct(structure), origin, rings, false);
        long vanillaMs = (System.nanoTime() - start) / 1_000_000;
        int vanillaFiles = countRegionFiles(level) - filesBefore;
        BlockPos vanilla = found == null ? null : found.getFirst();

        boolean match = Objects.equals(engine, vanilla);
        String summary = name + ": " + (match ? "MATCH" : "MISMATCH")
            + " | engine " + status + " " + describe(engine) + " in " + engineMs + " ms, "
            + job.confirmations() + " confirmations, " + engineFiles + " new region files"
            + " | vanilla " + describe(vanilla) + " in " + vanillaMs + " ms, " + vanillaFiles + " new region files";
        if (match) {
            MNapBase.LOGGER.info("bench: {}", summary);
        } else {
            MNapBase.LOGGER.warn("bench: {}", summary);
        }
        source.sendSuccess(() -> Component.literal(summary), false);
        return Command.SINGLE_SUCCESS;
    }

    // /mnapfixes biomeparity <biome> [radius]: vanilla's biome search, then BiomeSearchJob stepped to its end in
    // tick-budget steps (search.tickBudgetMs), from the same spot with MnA's predicate.  Radius defaults to 6400.
    private static int biomeParity(CommandContext<CommandSourceStack> ctx, int radius) {
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "biome");
        CommandSourceStack source = ctx.getSource();
        ServerLevel level = source.getLevel();
        BlockPos origin = BlockPos.containing(source.getPosition());
        String name = "biomeparity " + id + " from " + origin.toShortString() + ", radius " + radius;

        Biome biome = level.registryAccess().registryOrThrow(Registries.BIOME).get(id);
        if (biome == null) {
            source.sendFailure(Component.literal(name + ": not a biome"));
            return 0;
        }
        // MnA's predicate (WorldUtils.lambda$locateBiome$0)
        Predicate<Holder<Biome>> predicate = holder -> holder.isBound() && holder.get().equals(biome);

        long start = System.nanoTime();
        Pair<BlockPos, Holder<Biome>> found = level.findClosestBiome3d(predicate, origin, radius, 8, 64);
        long vanillaMs = (System.nanoTime() - start) / 1_000_000;
        BlockPos vanilla = found == null ? null : found.getFirst();

        BiomeSearchJob job = new BiomeSearchJob(level, predicate, origin, radius, 8, 64);
        SearchJob.Status status;
        do {
            status = job.step(MnapConfig.tickBudgetNanos());
        } while (status == SearchJob.Status.RUNNING);
        BlockPos engine = status == SearchJob.Status.FOUND ? job.result() : null;

        boolean match = Objects.equals(engine, vanilla);
        String summary = name + ": " + (match ? "MATCH" : "MISMATCH")
            + " | vanilla " + describe(vanilla) + " in " + vanillaMs + " ms"
            + " | engine " + status + " " + describe(engine) + " in " + job.workNanos() / 1_000_000 + " ms, "
            + job.steps() + " steps, " + job.columns() + " columns, longest step "
            + job.longestStepNanos() / 1_000_000 + " ms";
        if (match) {
            MNapBase.LOGGER.info("bench: {}", summary);
        } else {
            MNapBase.LOGGER.warn("bench: {}", summary);
        }
        source.sendSuccess(() -> Component.literal(summary), false);
        return Command.SINGLE_SUCCESS;
    }

    // /mnapfixes biomenew <biome> <radius>: BiomePatchProbe's "New Generation Only" biome walk, unpaced (dev
    // single-player only); the summary goes to the log and to chat.
    private static int biomeNew(CommandContext<CommandSourceStack> ctx) {
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "biome");
        int radius = IntegerArgumentType.getInteger(ctx, "radius");
        CommandSourceStack source = ctx.getSource();
        ServerLevel level = source.getLevel();
        Biome biome = level.registryAccess().registryOrThrow(Registries.BIOME).get(id);
        if (biome == null) {
            source.sendFailure(Component.literal("biomenew " + id + ": not a biome"));
            return 0;
        }
        String refusal = BiomeSearchJob.refusal(level);
        if (refusal != null) {
            source.sendFailure(Component.literal("biomenew " + id + ": " + refusal));
            return 0;
        }
        // MnA's predicate (WorldUtils.lambda$locateBiome$0), as the compass uses it.
        String summary = BiomePatchProbe.walk(level, holder -> holder.isBound() && holder.get().equals(biome),
            BlockPos.containing(source.getPosition()), radius).summary();
        source.sendSuccess(() -> Component.literal(summary), false);
        return Command.SINGLE_SUCCESS;
    }

    // /mnapfixes biomenewparity <biome> <radius>: the real "New Generation Only" BiomeSearchJob, paced as the
    // compass runs it, then BiomePatchProbe's walk from the same spot.  Their NEW columns must match:
    // BiomePatchCheck's memories may only save work.  Dev single-player only (the walk is unpaced).
    private static int biomeNewParity(CommandContext<CommandSourceStack> ctx) {
        ResourceLocation id = ResourceLocationArgument.getId(ctx, "biome");
        int radius = IntegerArgumentType.getInteger(ctx, "radius");
        CommandSourceStack source = ctx.getSource();
        ServerLevel level = source.getLevel();
        BlockPos origin = BlockPos.containing(source.getPosition());
        String name = "biomenewparity " + id + " from " + origin.toShortString() + ", radius " + radius;

        Biome biome = level.registryAccess().registryOrThrow(Registries.BIOME).get(id);
        if (biome == null) {
            source.sendFailure(Component.literal(name + ": not a biome"));
            return 0;
        }
        String refusal = BiomeSearchJob.refusal(level);
        if (refusal != null) {
            source.sendFailure(Component.literal(name + ": " + refusal));
            return 0;
        }
        // MnA's predicate (WorldUtils.lambda$locateBiome$0), as the compass uses it.
        Predicate<Holder<Biome>> predicate = holder -> holder.isBound() && holder.get().equals(biome);

        int startTick = level.getServer().getTickCount();
        BiomeSearchJob job = new BiomeSearchJob(level, predicate, origin, radius, 8, 64, true);
        // No step limit, as for the compass's biome search.
        SearchScheduler.start(job, MnapConfig::tickBudgetNanos, done -> {
            int ticks = level.getServer().getTickCount() - startTick;
            BlockPos engine = done.status() == SearchJob.Status.FOUND ? done.result() : null;
            BiomePatchProbe.Walk walk = BiomePatchProbe.walk(level, predicate, origin, radius);
            boolean match = Objects.equals(engine, walk.found());
            String summary = name + ": " + (match ? "MATCH" : "MISMATCH")
                + " | job " + done.status() + " " + describe(engine) + " after " + ticks + " ticks, work "
                + done.workNanos() / 1_000_000 + " ms, longest step " + done.longestStepNanos() / 1_000_000
                + " ms, " + done.columns() + " columns; check: " + done.checkSummary()
                + " | walk " + describe(walk.found());
            if (match) {
                MNapBase.LOGGER.info("bench: {}", summary);
            } else {
                MNapBase.LOGGER.warn("bench: {}", summary);
            }
            source.sendSuccess(() -> Component.literal(summary), false);
        });
        MNapBase.LOGGER.info("bench: {} started", name);
        source.sendSuccess(() -> Component.literal(name + ": started"), false);
        return Command.SINGLE_SUCCESS;
    }

    // A position for the summaries, or "none".
    private static String describe(BlockPos pos) {
        return pos == null ? "none" : pos.toShortString();
    }

    // Region files of any size in this dimension's folder.  The difference before and after a search is how many
    // files it created (vanilla's saved-data check creates an empty one for each region it looks into).  -1 if the
    // folder can't be listed.
    private static int countRegionFiles(ServerLevel level) {
        Path regionDir = DimensionType.getStorageFolder(level.dimension(),
            level.getServer().getWorldPath(LevelResource.ROOT)).resolve("region");
        if (!Files.isDirectory(regionDir)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(regionDir)) {
            return (int) files.count();
        } catch (IOException e) {
            return -1;
        }
    }

    // /mnapfixes skipknown <structure> <rings> <count> engine|vanilla: runs 'count' skip-known searches in a row
    // from one spot.  Each hit claims its start, so the next search
    // skips it.  Compare the lists from two copies of one world: one run with the engine; one with vanilla.
    private static int runSkipKnown(CommandContext<CommandSourceStack> ctx, boolean useEngine)
            throws CommandSyntaxException {
        Holder.Reference<Structure> structure = ResourceKeyArgument.getStructure(ctx, "structure");
        int rings = IntegerArgumentType.getInteger(ctx, "rings");
        int count = IntegerArgumentType.getInteger(ctx, "count");
        CommandSourceStack source = ctx.getSource();
        BlockPos origin = BlockPos.containing(source.getPosition());
        ServerLevel level = source.getLevel();
        String name = "skipknown " + (useEngine ? "engine" : "vanilla") + " " + structure.key().location()
            + " from " + origin.toShortString() + ", " + rings + " rings";

        RandomSpreadStructurePlacement placement = SearchJob.soleRandomSpread(level, structure);
        if (placement == null) {
            source.sendFailure(Component.literal(name + ": not a single random-spread placement; vanilla handles it"));
            return 0;
        }

        List<String> results = new ArrayList<>();
        long start = System.nanoTime();
        for (int i = 0; i < count; i++) {
            BlockPos found;
            if (useEngine) {
                SearchJob job = new SearchJob(level, structure, placement, origin, rings, true);
                SearchJob.Status status;
                do {
                    status = job.step(50_000_000L);
                } while (status == SearchJob.Status.RUNNING);
                found = status == SearchJob.Status.FOUND ? job.result() : null;
            } else {
                Pair<BlockPos, Holder<Structure>> pair = level.getChunkSource().getGenerator()
                    .findNearestMapStructure(level, HolderSet.direct(structure), origin, rings, true);
                found = pair == null ? null : pair.getFirst();
            }
            results.add(describe(found));
            if (found == null) {
                break;
            }
        }
        long totalMs = (System.nanoTime() - start) / 1_000_000;

        String summary = name + ": " + String.join(" ; ", results) + " | " + totalMs + " ms";
        MNapBase.LOGGER.info("bench: {}", summary);
        source.sendSuccess(() -> Component.literal(summary), false);
        return Command.SINGLE_SUCCESS;
    }
}
