package com.hoyin1600p.cma.replay;

import net.minecraft.client.Minecraft;

import java.util.concurrent.Callable;

/**
 * A ReplayMod call queued on Minecraft's task queue, outside CMA's action tick. ReplayMod's open, jump and leave paths
 * run nested client ticks and their own render loop, which must not happen inside the CMA tick that started them.
 */
final class ScheduledCall<T> {
    private volatile boolean done;
    private volatile T result;
    private volatile Throwable failure;
    private boolean cancelled;
    private boolean started;

    private ScheduledCall() {
    }

    static <T> ScheduledCall<T> submit(Minecraft minecraft, Callable<T> body) {
        ScheduledCall<T> call = new ScheduledCall<>();
        minecraft.tell(() -> call.run(body));
        return call;
    }

    private void run(Callable<T> body) {
        synchronized (this) {
            if (cancelled) { done = true; return; }
            started = true;
        }
        try {
            result = body.call();
        } catch (Throwable throwable) {
            failure = throwable;
        } finally {
            done = true;
        }
    }

    boolean done() {
        return done;
    }

    /** A queued call can be withdrawn; a ReplayMod operation already running cannot be interrupted safely. */
    synchronized void cancel() {
        cancelled = true;
        if (!started) done = true;
    }

    T result() {
        return result;
    }

    void rethrow() {
        Throwable throwable = failure;
        if (throwable == null) {
            return;
        }
        if (throwable instanceof RuntimeException runtime) {
            throw runtime;
        }
        if (throwable instanceof Error error) {
            throw error;
        }
        throw new IllegalStateException("ReplayMod call failed: " + throwable, throwable);
    }
}
