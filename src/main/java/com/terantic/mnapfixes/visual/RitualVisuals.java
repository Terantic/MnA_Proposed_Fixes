package com.terantic.mnapfixes.visual;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import com.mna.rituals.effects.WorldUtils;
import com.terantic.mnapfixes.MNapBase;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;

// What players near a Ritual of Locating see and hear while MnA searches, and when the search ends.  The ritual
// itself is over as soon as its search starts, so without this nothing happens at its centre until the compass or
// the reagents turn up.  MnA's search does the calling; nothing here runs every tick.
// Placeholder visuals: a real design can replace the drawing without touching the search.
// Server thread only.  Each method catches its own errors, because begin runs inside MnA's ritual.
public final class RitualVisuals {

    // Shortest time between two particle rings, and between two chimes, in ticks.
    private static final int RING_TICKS = 5;
    private static final int CHIME_TICKS = 20;

    // The rituals still waiting for their search.  Compass searches are never in here, so they draw nothing.
    private static final Map<CompletableFuture<BlockPos>, Waiting> waiting = new HashMap<>();

    // One of those rituals: where it is, and the game time from which it may draw and chime again.
    private static final class Waiting {
        private final ServerLevel level;
        private final BlockPos center;
        private long nextRingAt;
        private long nextChimeAt;

        private Waiting(ServerLevel level, BlockPos center) {
            this.level = level;
            this.center = center;
        }
    }

    // A ritual has just started this search.  Show the first ring, and the ending when it comes.
    public static void begin(CompletableFuture<BlockPos> search, ServerLevel level, BlockPos center) {
        // A search MnA could answer at once (an unknown ID) is done already: only the ending is left to show.
        if (!search.isDone()) {
            waiting.put(search, new Waiting(level, center));
            progress(search, 0);
        }
        search.whenComplete((target, error) -> {
            waiting.remove(search);
            // A search that ends because the server stops has no answer to show.
            if (!level.getServer().isRunning()) {
                return;
            }
            if (target == null) {
                miss(level, center);
            } else {
                found(level, center, target);
            }
        });
    }

    // The search has reached this ring of MnA's 100: a circle of particles that is wider the further out it is,
    // and a chime that is higher.  Near the ritual the search passes several rings a second, so not every call draws.
    public static void progress(CompletableFuture<BlockPos> search, int ring) {
        Waiting ritual = waiting.get(search);
        if (ritual == null) {
            return;
        }
        try {
            ServerLevel level = ritual.level;
            BlockPos center = ritual.center;
            long now = level.getGameTime();
            double fraction = Math.min(1.0, (double) ring / WorldUtils.STRUCTURE_SEARCH_RADIUS);
            if (now >= ritual.nextRingAt) {
                ritual.nextRingAt = now + RING_TICKS;
                double radius = 4.0 + 10.0 * fraction;
                for (int i = 0; i < 32; i++) {
                    double angle = 2 * Math.PI * i / 32;
                    level.sendParticles(ParticleTypes.END_ROD,
                        center.getX() + 0.5 + radius * Math.cos(angle), center.getY() + 0.5,
                        center.getZ() + 0.5 + radius * Math.sin(angle),
                        1, 0, 0, 0, 0);
                }
            }
            if (now >= ritual.nextChimeAt) {
                ritual.nextChimeAt = now + CHIME_TICKS;
                level.playSound(null, center, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS,
                    1.0f, (float) (0.5 + 1.5 * fraction));
            }
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("RitualVisuals: progress failed", e);
        }
    }

    // We found a thing.  Make the line of shinies point towards where the found thing was.
    // No sound of ours: MnA plays the lodestone compass's when its new compass appears.
    // Horizontal only: a structure's locate point is at Y 0, and a biome's Y is only the sample height.
    private static void found(ServerLevel level, BlockPos center, BlockPos target) {
        try {
            double dx = target.getX() - center.getX();
            double dz = target.getZ() - center.getZ();
            double length = Math.sqrt(dx * dx + dz * dz);
            if (length > 0) {
                for (int i = 1; i <= 30; i++) {
                    double distance = i * 0.5;
                    level.sendParticles(ParticleTypes.HAPPY_VILLAGER,
                        center.getX() + 0.5 + dx / length * distance, center.getY() + 1.0,
                        center.getZ() + 0.5 + dz / length * distance,
                        2, 0.05, 0.05, 0.05, 0);
                }
            }
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("RitualVisuals: found failed", e);
        }
    }

    // No target found.  Poof and a disappointed villager noise for you.
    private static void miss(ServerLevel level, BlockPos center) {
        try {
            level.sendParticles(ParticleTypes.LARGE_SMOKE,
                center.getX() + 0.5, center.getY() + 0.5, center.getZ() + 0.5,
                40, 1.5, 0.5, 1.5, 0.02);
            level.playSound(null, center, SoundEvents.VILLAGER_NO, SoundSource.BLOCKS, 1.0f, 1.0f);
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("RitualVisuals: miss failed", e);
        }
    }

    private RitualVisuals() {}
}
