package com.terantic.mnapfixes.search;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import com.terantic.mnapfixes.MNapBase;
import com.terantic.mnapfixes.config.MnapConfig;

import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

// Runs paced searches a step at a time, at the end of each server tick.  The searches wait in a line: each tick
// the first searchesPerTick of them take a step and go to the back (0 in the config: all of them).
// A ritual's search joins by asking in each tick its ritual is held, and steps only in those ticks.
@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public class SearchScheduler {

    // asks: true for a ritual's search, which may step only in a tick where its ritual asked.
    private record Entry(PacedSearch job, LongSupplier budgetNanos, int maxSteps, boolean asks, Runnable onDone) {}

    // Only touched on the server thread (commands, ticks, and the stop event all run there), so no locking.
    private static final List<Entry> running = new ArrayList<>();

    // The rotation last logged: how many searches were taking turns, and how many per tick (0, 0: off).
    private static int loggedSearches;
    private static int loggedTurns;

    // The ritual searches that asked for a step this tick.  Jobs compare by identity.
    private static final Set<PacedSearch> asked = new HashSet<>();

    // No step limit--used for biome searches and the bench.
    public static <J extends PacedSearch> void start(J job, LongSupplier budgetNanos, Consumer<J> onDone) {
        start(job, budgetNanos, Integer.MAX_VALUE, onDone);
    }

    // After maxSteps steps, a job that is still running gives up (GAVE_UP) and finishes like any other.
    public static <J extends PacedSearch> void start(J job, LongSupplier budgetNanos, int maxSteps,
            Consumer<J> onDone) {
        running.add(new Entry(job, budgetNanos, maxSteps, false, () -> onDone.accept(job)));
    }

    // Takes a search out of the line.  No callback.  Compass uses this on a logout--or when a new search starts.
    public static void cancel(PacedSearch job) {
        running.removeIf(entry -> entry.job() == job);
    }

    // A ritual's search, stepped here like any other, but only in ticks where its ritual calls this; call it
    // once in each tick the ritual is held.  The first call puts the search at the back of the line; a tick
    // without a call takes it out of the line.  onDone runs once, when the search ends.
    public static void ask(PacedSearch job, int maxSteps, Runnable onDone) {
        asked.add(job);
        for (Entry entry : running) {
            if (entry.job() == job) {
                return;
            }
        }
        running.add(new Entry(job, MnapConfig::tickBudgetNanos, maxSteps, true, onDone));
    }

    // At each tick's end, drop ritual searches whose ritual didn't ask, then the front of the line takes its turns.
    @SubscribeEvent
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        // A ritual's search whose ritual didn't ask this tick leaves the line, without a step.
        running.removeIf(entry -> entry.asks() && !asked.contains(entry.job()));
        asked.clear();
        // Read every tick, so an edited config applies at once.
        int perTick = MnapConfig.searchesPerTick();
        int turns = perTick == 0 ? running.size() : Math.min(perTick, running.size());
        logRotation(turns < running.size() ? perTick : 0);
        if (turns == 0) {
            return;
        }
        // The front of the line takes its turns; each search that is still running goes to the back.
        List<Entry> stepping = new ArrayList<>(running.subList(0, turns));
        running.subList(0, turns).clear();
        List<Entry> finished = new ArrayList<>();
        for (Entry entry : stepping) {
            PacedSearch job = entry.job();
            if (job.step(entry.budgetNanos().getAsLong()) == SearchJob.Status.RUNNING
                    && job.steps() >= entry.maxSteps()) {
                job.giveUp();
            }
            if (job.status() == SearchJob.Status.RUNNING) {
                running.add(entry);
            } else {
                finished.add(entry);
            }
        }
        // Callbacks run after the loop, so one may start a new job without disturbing the line.
        for (Entry entry : finished) {
            try {
                entry.onDone().run();
            } catch (RuntimeException e) {
                MNapBase.LOGGER.error("SearchScheduler: completion callback failed", e);
            }
        }
    }

    // Log when searches start taking turns, when their number or the turns per tick change, and when the
    // rotation ends.  perTick is 0 while every search can step.
    private static void logRotation(int perTick) {
        int searches = perTick == 0 ? 0 : running.size();
        if (searches == loggedSearches && perTick == loggedTurns) {
            return;
        }
        if (perTick == 0) {
            MNapBase.LOGGER.info("SearchScheduler: rotation off");
        } else {
            MNapBase.LOGGER.info("SearchScheduler: rotation on, {} searches taking turns, {} per tick", searches, perTick);
        }
        loggedSearches = searches;
        loggedTurns = perTick;
    }

    // Jobs hold their ServerLevel.  In single-player the next world reuses this static list, so empty it here.
    @SubscribeEvent
    public static void onServerStopping(ServerStoppingEvent event) {
        if (!running.isEmpty()) {
            MNapBase.LOGGER.info("SearchScheduler: dropping {} unfinished search(es)", running.size());
            running.clear();
        }
        asked.clear();
        loggedSearches = 0;
        loggedTurns = 0;
    }
}
