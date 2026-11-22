package com.terantic.mnapfixes.search;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.resources.ResourceLocation;

// This is a bit extra, but it allows for a locate ritual's progress to be saved as ForgeData to hold across a save and reload (or chunk reload).
// It's only written and made while the search is running.
public class RitualProgress {

    private static final String KEY = "mnapfixes_search";

    public static void save(Entity ritual, SearchJob job) {
        CompoundTag progress = new CompoundTag();
        progress.putString("Structure", structureId(job));
        progress.putInt("Candidates", job.candidates());
        progress.putInt("HeldTicks", job.steps());
        ritual.getPersistentData().put(KEY, progress);
    }

    // Continue from saved progress if something was saved for this struct.  True if resumed.
    public static boolean resume(Entity ritual, SearchJob job) {
        CompoundTag progress = ritual.getPersistentData().getCompound(KEY);
        if (!progress.getString("Structure").equals(structureId(job))) {
            return false;
        }
        job.resume(progress.getInt("Candidates"), progress.getInt("HeldTicks"));
        return true;
    }

    public static void saveBiome(Entity ritual, BiomeSearchJob job, ResourceLocation biome) {
        CompoundTag progress = new CompoundTag();
        progress.putString("Biome", biome.toString());
        progress.putInt("Columns", job.columns());
        progress.putInt("HeldTicks", job.steps());
        ritual.getPersistentData().put(KEY, progress);
    }

    // Continue from saved progress if something was saved for this biome.  True if resumed.
    public static boolean resumeBiome(Entity ritual, BiomeSearchJob job, ResourceLocation biome) {
        CompoundTag progress = ritual.getPersistentData().getCompound(KEY);
        if (!progress.getString("Biome").equals(biome.toString())) {
            return false;
        }
        job.resume(progress.getInt("Columns"), progress.getInt("HeldTicks"));
        return true;
    }

    private static String structureId(SearchJob job) {
        return job.structure().unwrapKey().map(key -> key.location().toString()).orElse("");
    }
}
