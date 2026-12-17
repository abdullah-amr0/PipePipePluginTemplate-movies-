package com.abdullah.movies.util;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tiny in-memory LRU cache with a per-entry time to live.
 *
 * <p>Search pages and player extraction are dominated by remote HTML/API requests, so
 * keeping successful results for a few minutes makes repeated searches and reopening the
 * same movie or series instant without ever serving stale stream tokens for long.</p>
 */
public final class Cache {

    private static final int MAX_ENTRIES = 300;
    private static final Map<String, Entry> ENTRIES =
            new LinkedHashMap<String, Entry>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(final Map.Entry<String, Entry> eldest) {
                    return size() > MAX_ENTRIES;
                }
            };
    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

    private Cache() {
    }

    @SuppressWarnings("unchecked")
    public static <T> T getOrLoad(final String key, final long ttlMillis,
                                  final Callable<T> loader) throws Exception {
        final Object cached = get(key);
        if (cached != null) {
            return (T) cached;
        }
        final Object lock = LOCKS.computeIfAbsent(key, k -> new Object());
        try {
            synchronized (lock) {
                final Object second = get(key);
                if (second != null) {
                    return (T) second;
                }
                final T value = loader.call();
                if (value != null) {
                    put(key, value, ttlMillis);
                }
                return value;
            }
        } finally {
            LOCKS.remove(key, lock);
        }
    }

    public static void clear() {
        synchronized (ENTRIES) {
            ENTRIES.clear();
        }
    }

    private static Object get(final String key) {
        synchronized (ENTRIES) {
            final Entry entry = ENTRIES.get(key);
            if (entry == null) {
                return null;
            }
            if (entry.expiresAt < System.currentTimeMillis()) {
                ENTRIES.remove(key);
                return null;
            }
            return entry.value;
        }
    }

    private static void put(final String key, final Object value, final long ttlMillis) {
        synchronized (ENTRIES) {
            ENTRIES.put(key, new Entry(value, System.currentTimeMillis() + ttlMillis));
        }
    }

    private static final class Entry {
        final Object value;
        final long expiresAt;

        Entry(final Object value, final long expiresAt) {
            this.value = value;
            this.expiresAt = expiresAt;
        }
    }
}
