package com.terantic.mnapfixes.config;

import com.terantic.mnapfixes.MNapBase;

import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.event.config.ModConfigEvent;

// The addon's server settings: <world>/serverconfig/mnapfixes-server.toml.  Forge loads the file when the
// server starts and sends it to each client when it logs in.  A pack's defaults for new worlds go in
// defaultconfigs/mnapfixes-server.toml.
public final class MnapConfig {

    // The layout of the file.  Built once, below; Forge fills it from the file at server start.
    public static final ForgeConfigSpec SPEC;

    // Handles to the settings (not the values themselves).
    private static final ForgeConfigSpec.IntValue TICK_BUDGET_MS;
    private static final ForgeConfigSpec.IntValue STRUCTURE_GIVE_UP_STEPS;
    private static final ForgeConfigSpec.IntValue UNPACED_CAP_MS;
    private static final ForgeConfigSpec.BooleanValue BIOME_NEW_MODE;
    private static final ForgeConfigSpec.IntValue BIOME_NEW_RADIUS;
    private static final ForgeConfigSpec.BooleanValue DEBUG_COMMANDS;
    private static final ForgeConfigSpec.IntValue SEARCHES_PER_TICK;

    static {
        ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();

        builder.push("search");
        TICK_BUDGET_MS = builder
            .comment("Work per paced search per server tick, in milliseconds.",
                     "A step can run over by one candidate or column, and by a slow structure confirmation.")
            .defineInRange("tickBudgetMs", 10, 1, 40);

        STRUCTURE_GIVE_UP_STEPS = builder
            .comment("Steps a compass or Ritual of Locating structure search may take before it gives up.",
                     "A search takes at most one step per server tick, so 2400 is at least 2 minutes at 20 TPS (see searchesPerTick).",
                     "Total work is about tickBudgetMs x this (24 s at the defaults), so a lower budget gives up sooner.",
                     "Read when a search starts, and when a ritual resumes after a restart.",
                     "Biome searches have no step limit; the edge of their spiral ends them.")
            .defineInRange("structureGiveUpSteps", 2400, 200, 36000);

        UNPACED_CAP_MS = builder
            .comment("The longest one unpaced structure search may run, in milliseconds; the server does nothing else meanwhile.",
                     "Unpaced: a call into Mana and Artifice's own locate that must answer at once (from another mod, or from a",
                     "compass or ritual whose paced search couldn't run).  At the cap the search ends as not found.",
                     "Searches the engine refuses (vanilla's stronghold, for one) run vanilla's own search, without this cap.",
                     "Keep it well under max-tick-time in server.properties (60000 by default).")
            .defineInRange("unpacedCapMs", 5000, 100, 30000);

        SEARCHES_PER_TICK = builder
            .comment("How many paced searches may take a step each server tick; the others wait their turn, first come,",
                     "first served.  Each step does up to tickBudgetMs of work, so this times tickBudgetMs bounds the paced",
                     "work per tick.  Results don't change, only how long players wait.  0: no limit.  Read every tick.")
            .defineInRange("searchesPerTick", 2, 0, 64);

        builder.pop();

        builder.push("biomeNewMode");
        BIOME_NEW_MODE = builder
            .comment("Biome compasses' \"New Generation Only\" mode, added by this mod: a plain use toggles it, and a search",
                     "in it skips any match whose biome patch (the connected area of that biome) already has a generated",
                     "chunk within radiusChunks.  Off: no toggle; every Biome compass searches normally and its tooltip",
                     "says \"New Generation and Existing Chunks\".  Compasses keep their stored mode, so turning this back on",
                     "restores it.  On a dedicated server, a player's tooltips follow a change when they next join.")
            .define("enabled", true);

        BIOME_NEW_RADIUS = builder
            .comment("How far, in chunks, the \"New Generation Only\" check looks from a match for a generated chunk of its",
                     "biome patch.  Smaller finds results nearer explored land, and checks faster.  Read when a search starts.")
            .defineInRange("radiusChunks", 16, 1, 16);

        builder.pop();

        builder.push("debug");
        DEBUG_COMMANDS = builder
            .comment("The /mnapfixes developer commands (benchmarks, parity checks, probes), for operators (level 2).",
                     "Off by default: several run unpaced and can freeze the server (biomenew for up to a minute), and some",
                     "change the world (skipknown claims structures; adjusterrace adds spell adjusters that stay until a",
                     "restart).  Checked at each use; a player's command list (tab completion) follows a change when they",
                     "next join or respawn.")
            .define("commands", false);

        builder.pop();

        SPEC = builder.build();
    }

    private MnapConfig() {}

    // A setting's value, or its default while no server config is loaded (no world open yet).
    private static <T> T value(ForgeConfigSpec.ConfigValue<T> setting) {
        return SPEC.isLoaded() ? setting.get() : setting.getDefault();
    }

    // Work per paced search per server tick, in nanoseconds.  Asked at every step.
    public static long tickBudgetNanos() {
        return value(TICK_BUDGET_MS) * 1_000_000L;
    }

    // Steps a structure search may take before it gives up.  Read once, when the search starts.
    public static int structureGiveUpSteps() {
        return value(STRUCTURE_GIVE_UP_STEPS);
    }

    // The longest one unpaced search may run, in nanoseconds.  Read once, when the search starts.
    public static long unpacedCapNanos() {
        return value(UNPACED_CAP_MS) * 1_000_000L;
    }

    // How many paced searches may step each server tick (0: no limit).  Read every tick.
    public static int searchesPerTick() {
        return value(SEARCHES_PER_TICK);
    }

    // Biome "New Generation Only" on or off.  Read at each toggle, search start, delivery and tooltip.
    // In a tooltip on a dedicated server's client, this is the copy the server sent at login.
    public static boolean biomeNewModeEnabled() {
        return value(BIOME_NEW_MODE);
    }

    // How far the biome "New Generation Only" check looks from a match, in chunks.  Read once, when the search starts.
    public static int biomeNewRadiusChunks() {
        return value(BIOME_NEW_RADIUS);
    }

    // The /mnapfixes developer commands on or off.  Checked at each use, and whenever a command list is sent.
    public static boolean debugCommandsEnabled() {
        return value(DEBUG_COMMANDS);
    }

    // Log every setting each time Forge loads or reloads the file.
    public static void onLoad(ModConfigEvent.Loading event) {
        log("loaded", event);
    }

    public static void onReload(ModConfigEvent.Reloading event) {
        log("reloaded", event);
    }

    private static void log(String what, ModConfigEvent event) {
        if (event.getConfig().getSpec() == SPEC) {
            MNapBase.LOGGER.info("config: {} {}, tickBudgetMs={}, structureGiveUpSteps={}, unpacedCapMs={}, "
                + "searchesPerTick={}, biomeNewMode={}, radiusChunks={}, debugCommands={}", what,
                event.getConfig().getFileName(), TICK_BUDGET_MS.get(), STRUCTURE_GIVE_UP_STEPS.get(),
                UNPACED_CAP_MS.get(), SEARCHES_PER_TICK.get(), BIOME_NEW_MODE.get(), BIOME_NEW_RADIUS.get(),
                DEBUG_COMMANDS.get());
        }
    }
}
