package com.ultikits.plugins.economy.service;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** A slow interval may skip a trigger, but must never queue a backlog of runs. */
final class ScheduledWork {
    private final AtomicBoolean busy = new AtomicBoolean();

    void submit(Executor executor, Runnable work) {
        if (!busy.compareAndSet(false, true)) {
            return;
        }
        try {
            executor.execute(() -> {
                try {
                    work.run();
                } finally {
                    busy.set(false);
                }
            });
        } catch (RuntimeException rejected) {
            busy.set(false);
            throw rejected;
        }
    }
}
