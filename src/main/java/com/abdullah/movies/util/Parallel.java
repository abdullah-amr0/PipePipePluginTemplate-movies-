package com.abdullah.movies.util;

import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Shared daemon thread pool for overlapping independent HTTP requests. */
public final class Parallel {

    private static final ExecutorService POOL = Executors.newCachedThreadPool(runnable -> {
        final Thread thread = new Thread(runnable, "movieshub-worker");
        thread.setDaemon(true);
        return thread;
    });

    private Parallel() {
    }

    public static <T> Future<T> submit(final Callable<T> task) {
        return POOL.submit(task);
    }

    /**
     * Waits for a task, returning {@code timeoutFallback} if it takes too long. A real
     * failure is rethrown so callers can show the provider's friendly message.
     */
    public static <T> T get(final Future<T> future, final long timeoutMillis,
                            final T timeoutFallback) throws Exception {
        if (future == null) {
            return timeoutFallback;
        }
        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (final TimeoutException e) {
            future.cancel(true);
            return timeoutFallback;
        } catch (final InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw e;
        } catch (final ExecutionException e) {
            future.cancel(true);
            final Throwable cause = e.getCause();
            if (cause instanceof Exception) {
                throw (Exception) cause;
            }
            throw e;
        }
    }

    /** Same as {@link #get} but treats a failure like a timeout. */
    public static <T> T getQuietly(final Future<T> future, final long timeoutMillis,
                                   final T fallback) {
        try {
            return get(future, timeoutMillis, fallback);
        } catch (final Exception e) {
            return fallback;
        }
    }
}
