package com.terantic.mnapfixes.visual;

import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.search.PacedSearch;

import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;

// Placeholder visuals for a Ritual of Locating held while its search runs.  Every visual is in this class.
// A real design can just replace things without touching the search itself.  Each method catches its own
// errors: progress runs inside MnA's ritual tick, where an exception would quit the ritual and spit out
// reagents, and found and miss run in the scheduler's end-of-tick callback.
public final class RitualVisuals {

    // Called once per tick held.  Every fifth step of the search: a ring of particles whose
    // radius grows as the search moves outward.
    // Every 20th step: a chime whose pitch rises with the search.
    public static void progress(ServerLevel level, BlockPos center, PacedSearch job) {
        try {
            double fraction = job.progress();
            if (job.steps() % 5 == 0) {
                double radius = 4.0 + 10.0 * fraction;
                for (int i = 0; i < 32; i++) {
                    double angle = 2 * Math.PI * i / 32;
                    level.sendParticles(ParticleTypes.END_ROD,
                        center.getX() + 0.5 + radius * Math.cos(angle), center.getY() + 0.5,
                        center.getZ() + 0.5 + radius * Math.sin(angle),
                        1, 0, 0, 0, 0);
                }
            }
            if (job.steps() % 20 == 0) {
                level.playSound(null, center, SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.BLOCKS,
                    1.0f, (float) (0.5 + 1.5 * fraction));
            }
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("RitualVisuals: progress failed", e);
        }
    }

    // We found a thing.  Make the line of shinies point towards where the found thing was.
    // And a player level up ding.
    // Horizontal only: a structure's locate point is at Y 0, and a biome's Y is only the sample height.
    public static void found(ServerLevel level, BlockPos center, BlockPos target) {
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
            level.playSound(null, center, SoundEvents.PLAYER_LEVELUP, SoundSource.BLOCKS, 1.0f, 1.0f);
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("RitualVisuals: found failed", e);
        }
    }

    // No target found.  Poof and a disappointed villager noise for you.
    public static void miss(ServerLevel level, BlockPos center) {
        try {
            level.sendParticles(ParticleTypes.LARGE_SMOKE,
                center.getX() + 0.5, center.getY() + 0.5, center.getZ() + 0.5,
                40, 1.5, 0.5, 1.5, 0.02);
            level.playSound(null, center, SoundEvents.VILLAGER_NO, SoundSource.BLOCKS, 1.0f, 1.0f);
        } catch (RuntimeException e) {
            MNapBase.LOGGER.error("RitualVisuals: miss failed", e);
        }
    }
}
