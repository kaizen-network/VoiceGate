package io.github.voicegate.paper;

import java.util.ArrayList;
import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;

/** The one main-thread task, every 2 ticks, that each feature adds its per-tick work to. Main thread only. */
final class Ticker implements Runnable {
    static final long PERIOD = 2;

    private final Logger log;
    private final List<Runnable> work = new ArrayList<>();

    Ticker(Logger log) {
        this.log = log;
    }

    void add(Runnable task) {
        work.add(task);
    }

    @Override public void run() {
        for (Runnable task : work) {
            // One failing feature must not stop the others.
            try {
                task.run();
            } catch (RuntimeException e) {
                log.log(Level.SEVERE, "A VoiceGate tick task failed", e);
            }
        }
    }
}
