package com.terantic.mnapfixes.search;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;

// This is a bit extra, but it allows for a locate ritual's progress to be saved as ForgeData to hold across
// a save and reload (or chunk reload).  It's written each tick while the search runs, and read when the
// ritual's search is set up again.  On resume the search walks past the saved count without checking: every
// candidate (or column) before it was a miss.  The "HeldTicks" key holds the search's step count.
public class RitualProgress {

    // The ritual entity's ForgeData key for the saved progress.
    private static final String KEY = "mnapfixes_search";

    // A structure search's progress: the structure's ID, candidates checked, and steps so far.
    public static void save(Entity ritual, SearchJob job) {
        CompoundTag progress = new CompoundTag();
        progress.putString("Structure", structureId(job));
        progress.putInt("Candidates", job.candidates());
        progress.putInt("HeldTicks", job.steps());
        ritual.getPersistentData().put(KEY, progress);
    }

    // Continue from saved progress if something was saved for this structure.  True if resumed.
    public static boolean resume(Entity ritual, SearchJob job) {
        CompoundTag progress = ritual.getPersistentData().getCompound(KEY);
        if (!progress.getString("Structure").equals(structureId(job))) {
            return false;
        }
        job.resume(progress.getInt("Candidates"), progress.getInt("HeldTicks"));
        return true;
    }

    // The same for a biome search: the biome's ID, columns checked, and steps so far.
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

    // The structure's registry ID, or "" if it has none.
    private static String structureId(SearchJob job) {
        return job.structure().unwrapKey().map(key -> key.location().toString()).orElse("");
    }
}
