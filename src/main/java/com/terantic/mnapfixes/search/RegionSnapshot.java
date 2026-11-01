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

public class RegionSnapshot {
    private static final Pattern REGION_FILE = Pattern.compile("^r\\.(-?[0-9]+)\\.(-?[0-9]+)\\.mca$");

    private final Set<Long> regionsWithData = new HashSet<>();
    private boolean complete = false;

    public RegionSnapshot(ServerLevel level) {
        Path regionDir = DimensionType.getStorageFolder(level.dimension(),
                level.getServer().getWorldPath(LevelResource.ROOT)).resolve("region");
        if (!Files.isDirectory(regionDir)) {
            complete = true;
            return;
        }
        try (Stream<Path> files = Files.find(regionDir, 1, 
            (path, attrs) -> attrs.isRegularFile() && attrs.size() >0)){
                files.forEach(path -> {
                    Matcher m = REGION_FILE.matcher(path.getFileName().toString());
                    if (m.matches()) {
                        regionsWithData.add(ChunkPos.asLong(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))));
                    }
                });
            complete = true;
            } catch (IOException | UncheckedIOException e) {
                MNapBase.LOGGER.warn("RegionSnapshot: could not list {}; treating every region as saved", regionDir, e);
            }
    }

    public boolean mayHaveSavedData(ChunkPos chunk) {
        return !complete || regionsWithData.contains(ChunkPos.asLong(chunk.getRegionX(), chunk.getRegionZ()));
    }

    public int size() {
        return regionsWithData.size();
    }
}
