package dev.proxyctl;

import java.util.concurrent.*;

final class Operation {
    final long deadline;
    final StringBuffer report = new StringBuffer();
    volatile String pluginId;
    volatile boolean cancelled;
    volatile Thread worker;
    Operation(int seconds) { deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds); }
    long remaining() throws TimeoutException {
        long remaining = deadline - System.nanoTime();
        if (cancelled || remaining <= 0) throw new TimeoutException("Operation deadline exceeded");
        return remaining;
    }
    void check() throws Exception {
        remaining();
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException("Operation interrupted");
    }
    boolean expired() { return cancelled || System.nanoTime() >= deadline || Thread.currentThread().isInterrupted(); }
    void await(Future<?> future) throws Exception { future.get(remaining(), TimeUnit.NANOSECONDS); }
    void await(ExecutorService executor) throws Exception {
        if (!executor.awaitTermination(remaining(), TimeUnit.NANOSECONDS)) throw new TimeoutException("Executor did not terminate before operation deadline");
    }
}
