package app.morphe.extension.newx.translation;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Shared in-memory translation cache with concurrent in-flight deduplication and epoch-guarded
 * invalidation across providers, post menus, inline/timeline/reply auto-translation, poll choices,
 * and articles.
 */
final class TranslationCache {
    @FunctionalInterface
    interface Loader {
        TranslationResult load() throws IOException;
    }

    private static final int MAX_ENTRIES = 512;
    private static final AtomicLong EPOCH = new AtomicLong();
    private static final LinkedHashMap<String, TranslationResult> CACHE =
            new LinkedHashMap<String, TranslationResult>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, TranslationResult> eldest) {
                    return size() > MAX_ENTRIES;
                }
            };
    private static final ConcurrentHashMap<String, CompletableFuture<TranslationResult>> IN_FLIGHT =
            new ConcurrentHashMap<>();
    private static final List<Runnable> CLEAR_LISTENERS = new CopyOnWriteArrayList<>();

    private TranslationCache() {
    }

    static long currentEpoch() {
        return EPOCH.get();
    }

    static void addClearListener(Runnable listener) {
        if (listener != null) CLEAR_LISTENERS.add(listener);
    }

    private static String textKey(
            TranslationProvider provider,
            String source,
            String target,
            String text
    ) {
        String providerKey = provider == null ? "" : provider.id() + "|" + provider.displayName();
        String sourceKey = source == null ? "" : source.toLowerCase(Locale.ROOT);
        String targetKey = target == null ? "" : target.toLowerCase(Locale.ROOT);
        return "T\u0000" + providerKey + "\u0000" + sourceKey + "\u0000" + targetKey + "\u0000" + text;
    }

    private static String postKey(
            TranslationProvider provider,
            String postId,
            String target
    ) {
        String providerKey = provider == null ? "" : provider.id() + "|" + provider.displayName();
        String targetKey = target == null ? "" : target.toLowerCase(Locale.ROOT);
        return "P\u0000" + providerKey + "\u0000" + targetKey + "\u0000" + postId;
    }

    static TranslationResult get(
            TranslationProvider provider,
            String source,
            String target,
            String text
    ) {
        if (text == null || text.isEmpty()) return null;
        String key = textKey(provider, source, target, text);
        synchronized (CACHE) {
            return CACHE.get(key);
        }
    }

    static void put(
            TranslationProvider provider,
            String source,
            String target,
            String text,
            TranslationResult result
    ) {
        if (text == null || text.isEmpty() || result == null) return;
        String key = textKey(provider, source, target, text);
        synchronized (CACHE) {
            CACHE.put(key, result);
        }
    }

    static void putIfEpoch(
            long expectedEpoch,
            TranslationProvider provider,
            String source,
            String target,
            String text,
            TranslationResult result
    ) {
        if (text == null || text.isEmpty() || result == null) return;
        String key = textKey(provider, source, target, text);
        synchronized (CACHE) {
            if (EPOCH.get() == expectedEpoch) {
                CACHE.put(key, result);
            }
        }
    }

    static TranslationResult getOrLoadText(
            TranslationProvider provider,
            String source,
            String target,
            String text
    ) throws IOException {
        if (text == null || text.isEmpty()) return new TranslationResult("", source);
        String key = textKey(provider, source, target, text);
        return getOrLoad(key, () -> provider.translateText(text, source, target));
    }

    static TranslationResult getOrLoadPost(
            TranslationProvider provider,
            String postId,
            String postText,
            String target
    ) throws IOException {
        if (postId == null || postId.trim().isEmpty()) {
            return provider.translatePost(postId, postText, target);
        }
        String key = postKey(provider, postId.trim(), target);
        return getOrLoad(key, () -> provider.translatePost(postId, postText, target));
    }

    static TranslationResult getOrLoad(String key, Loader loader) throws IOException {
        long startEpoch;
        synchronized (CACHE) {
            startEpoch = EPOCH.get();
            TranslationResult cached = CACHE.get(key);
            if (cached != null) return cached;
        }

        CompletableFuture<TranslationResult> created = new CompletableFuture<>();
        CompletableFuture<TranslationResult> existing = IN_FLIGHT.putIfAbsent(key, created);
        if (existing != null) {
            return awaitResult(existing);
        }

        try {
            TranslationResult result = loader.load();
            if (result != null) {
                synchronized (CACHE) {
                    if (EPOCH.get() == startEpoch) {
                        CACHE.put(key, result);
                    }
                }
            }
            created.complete(result);
            return result;
        } catch (IOException exception) {
            created.completeExceptionally(exception);
            throw exception;
        } catch (RuntimeException exception) {
            created.completeExceptionally(exception);
            throw exception;
        } catch (Error error) {
            created.completeExceptionally(error);
            throw error;
        } finally {
            IN_FLIGHT.remove(key, created);
        }
    }

    private static TranslationResult awaitResult(CompletableFuture<TranslationResult> future)
            throws IOException {
        try {
            return future.join();
        } catch (CompletionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof IOException io) throw io;
            if (cause instanceof RuntimeException runtime) throw runtime;
            if (cause instanceof Error error) throw error;
            throw new IOException("Translation request failed", cause);
        }
    }

    static void clear() {
        synchronized (CACHE) {
            EPOCH.incrementAndGet();
            CACHE.clear();
        }
        IN_FLIGHT.clear();
        for (Runnable listener : CLEAR_LISTENERS) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
            }
        }
    }
}
