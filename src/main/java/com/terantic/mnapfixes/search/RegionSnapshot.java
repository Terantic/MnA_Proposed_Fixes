package com.terantic.mnapfixes.search;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import com.terantic.mnapfixes.MNapBase;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.storage.LevelResource;

// Which of a level's region files held saved chunks when the level was first searched this session.  A chunk
// whose region has no file, or an empty one, was never saved, so no data from older worldgen can be there, and
// the search's shortcuts (the placement rule, BiomePrecheck) agree with vanilla.  Elsewhere vanilla reads saved
// data first, so the search leaves those chunks to vanilla's own check.
public class RegionSnapshot {

    // r.<regionX>.<regionZ>.mca
    private static final Pattern REGION_FILE = Pattern.compile("^r\\.(-?[0-9]+)\\.(-?[0-9]+)\\.mca$");

    // Regions with data, as ChunkPos.asLong(regionX, regionZ).
    private final Set<Long> regionsWithData = new HashSet<>();
    // False when the folder couldn't be listed; then every region counts as saved.
    private boolean complete = false;

    // Lists the dimension's region folder once.  Sizes come from the listing, which on Windows can lag behind a
    // file still open for writing; that can only hide chunks saved this session, which today's worldgen made.
    public RegionSnapshot(ServerLevel level) {
        Path regionDir = DimensionType.getStorageFolder(level.dimension(),
            level.getServer().getWorldPath(LevelResource.ROOT)).resolve("region");
        if (!Files.isDirectory(regionDir)) {
            complete = true;
            return;
        }
        try (Stream<Path> files = Files.find(regionDir, 1,
                (path, attrs) -> attrs.isRegularFile() && attrs.size() > 0)) {
            files.forEach(path -> {
                Matcher m = REGION_FILE.matcher(path.getFileName().toString());
                if (m.matches()) {
                    regionsWithData.add(ChunkPos.asLong(Integer.parseInt(m.group(1)),
                        Integer.parseInt(m.group(2))));
                }
            });
            complete = true;
        } catch (IOException | UncheckedIOException e) {
            MNapBase.LOGGER.warn("RegionSnapshot: could not list {}; treating every region as saved", regionDir, e);
        }
    }

    // False only when the listing worked and the chunk's region had no data in it.
    public boolean mayHaveSavedData(ChunkPos chunk) {
        return !complete || regionsWithData.contains(ChunkPos.asLong(chunk.getRegionX(), chunk.getRegionZ()));
    }

    // How many regions had data, for the log line.
    public int size() {
        return regionsWithData.size();
    }
}
