package com.ultikits.plugins.economy;

import org.mockbukkit.mockbukkit.ServerMock;

import java.util.function.BooleanSupplier;

final class WorkerTicks {
    private WorkerTicks() {}

    // MockBukkit starts queued work on the next tick. Reserve one more for global callbacks.
    static void finish(ServerMock server, BooleanSupplier complete) {
        server.getScheduler().performOneTick();
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!complete.getAsBoolean() || !server.getScheduler().getActiveWorkers().isEmpty()) {
            if (System.nanoTime() >= deadline) {
                throw new AssertionError("Scheduled work did not finish within five seconds");
            }
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
        }
        server.getScheduler().performOneTick();
    }
}
