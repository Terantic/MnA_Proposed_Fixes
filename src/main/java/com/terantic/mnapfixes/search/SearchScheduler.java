package com.terantic.mnapfixes.search;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

import com.terantic.mnapfixes.MNapBase;

import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

// Runs search jobs a slice at a time: each job gets one step at the end of every server tick.
@Mod.EventBusSubscriber(modid = MNapBase.MODID)
public class SearchScheduler {

    private record Entry(PacedSearch job, LongSupplier budgetNanos, int maxSteps, Runnable onDone) {}

    // Only touched on the server thread (commands, ticks, and the stop event all run there), so no locking.
    private static final List<Entry> running = new ArrayList<>();

    public static <J extends PacedSearch> void start(J job, LongSupplier budgetNanos, Consumer<J> onDone) {
        start(job, budgetNanos, Integer.MAX_VALUE, onDone);
    }

    // After maxSteps steps, a job that is still running gives up (GAVE_UP) and finishes like any other.
    public static <J extends PacedSearch> void start(J job, LongSupplier budgetNanos, int maxSteps, Consumer<J> onDone) {
        running.add(new Entry(job, budgetNanos, maxSteps, () -> onDone.accept(job)));
    }

    public static void cancel(PacedSearch job) {
        running.removeIf(entry -> entry.job() == job);
    }

    @SubscribeEvent 
    public static void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || running.isEmpty()) {
            return;
        }
        List<Entry> finished = new ArrayList<>();
        Iterator<Entry> iterator = running.iterator();
        while (iterator.hasNext()) {
            Entry entry = iterator.next();
            PacedSearch job = entry.job();
            if (job.step(entry.budgetNanos().getAsLong()) == SearchJob.Status.RUNNING && job.steps() >= entry.maxSteps()) {
                job.giveUp();
            }
            if (job.status() != SearchJob.Status.RUNNING) {
                iterator.remove();
                finished.add(entry);
            }
        }
        // Callbacks run after the loop, so one may start a new job without disturbing the iteration
        for (Entry entry : finished) {
            try {
                entry.onDone().run();
            } catch (RuntimeException e) {
                MNapBase.LOGGER.error("SearchScheduler: completion callback failed", e);
            }
        }
    }

    // Jobs hold their ServerLevel.  In single-player the next world reuses this static list, so empty it here.
    @SubscribeEvent 
    public static void onServerStopping(ServerStoppingEvent event) {
        if (!running.isEmpty()) {
            MNapBase.LOGGER.info("SearchScheduler: dropping {} unfinished search(es)", running.size());
            running.clear();
        }
    }
    
}
