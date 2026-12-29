package com.terantic.mnapfixes.debug;

import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import com.mna.items.artifice.ThaumaturgicCompass;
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
import com.terantic.mnapfixes.mixin.SpellCasterAccessor;
import com.terantic.mnapfixes.search.BiomePatchProbe;
import com.terantic.mnapfixes.search.BiomeSearchJob;
import com.terantic.mnapfixes.search.PacedSearch;
import com.terantic.mnapfixes.search.SearchScheduler;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.ResourceLocationArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.CompassItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.biome.Biome;

import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;


// Developer commands under /mnapfixes (op level 2, and only while the server config's debug.commands is on).
// biomeparity, biomenew and biomenewparity check the biome search; target reads the true-target API; adjusters and
// adjusterrace test the spell-adjuster fix.
@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public class BenchCommand {

    // Builds each subcommand, then registers them all under /mnapfixes.
    @SubscribeEvent
    public static void onRegisterCommands(RegisterCommandsEvent event) {
        MNapBase.LOGGER.info("Registering MNapFixes Debug Commands");

        LiteralArgumentBuilder<CommandSourceStack> adjusters = Commands.literal("adjusters")
            .executes(BenchCommand::adjusters);

        LiteralArgumentBuilder<CommandSourceStack> adjusterRace = Commands.literal("adjusterrace")
            .then(Commands.argument("threads", IntegerArgumentType.integer(2, 32))
                .then(Commands.argument("calls", IntegerArgumentType.integer(1, 100000))
                    .executes(BenchCommand::adjusterRace)));

        LiteralArgumentBuilder<CommandSourceStack> biomeParity = Commands.literal("biomeparity")
            .then(Commands.argument("biome", ResourceLocationArgument.id())
                .executes(ctx -> biomeParity(ctx, 6400))
                .then(Commands.argument("radius", IntegerArgumentType.integer(8, 6400))
                    .executes(ctx -> biomeParity(ctx, IntegerArgumentType.getInteger(ctx, "radius")))));

        LiteralArgumentBuilder<CommandSourceStack> target = Commands.literal("target")
            .executes(BenchCommand::target);

        LiteralArgumentBuilder<CommandSourceStack> biomeNew = Commands.literal("biomenew")
            .then(Commands.argument("biome", ResourceLocationArgument.id())
                .then(Commands.argument("radius", IntegerArgumentType.integer(8, 6400))
                    .executes(BenchCommand::biomeNew)));

        LiteralArgumentBuilder<CommandSourceStack> biomeNewParity = Commands.literal("biomenewparity")
            .then(Commands.argument("biome", ResourceLocationArgument.id())
                .then(Commands.argument("radius", IntegerArgumentType.integer(8, 6400))
                    .executes(BenchCommand::biomeNewParity)));

        event.getDispatcher().register(Commands.literal("mnapfixes")
            // Op level 2, and only while the server config's debug.commands is on.
            .requires(src -> src.hasPermission(2) && MnapConfig.debugCommandsEnabled())
            .then(adjusters)
            .then(adjusterRace)
            .then(biomeParity)
            .then(target)
            .then(biomeNew)
            .then(biomeNewParity));
    }

    // /mnapfixes adjusters: how many spell adjusters MnA has registered.
    private static int adjusters(CommandContext<CommandSourceStack> ctx) {
        int size = SpellCasterAccessor.mnapfixes$getAdjusters().size();
        String message = "adjusters: " + size + " registered";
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
        PacedSearch.Status status;
        do {
            status = job.step(MnapConfig.tickBudgetNanos());
        } while (status == PacedSearch.Status.RUNNING);
        BlockPos engine = status == PacedSearch.Status.FOUND ? job.result() : null;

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
            BlockPos engine = done.status() == PacedSearch.Status.FOUND ? done.result() : null;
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
}
