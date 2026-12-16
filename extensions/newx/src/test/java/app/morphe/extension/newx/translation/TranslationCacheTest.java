package app.morphe.extension.newx.translation;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class TranslationCacheTest {
    @Before
    public void resetCache() {
        TranslationCache.clear();
    }

    @Test
    public void cachesTextAndPostTranslationsAndClearsCleanly() throws Exception {
        AtomicInteger textCalls = new AtomicInteger();
        AtomicInteger postCalls = new AtomicInteger();
        TranslationProvider provider = new TranslationProvider() {
            @Override
            public String id() {
                return "stub";
            }

            @Override
            public String displayName() {
                return "Stub";
            }

            @Override
            public boolean supportsText() {
                return true;
            }

            @Override
            public TranslationResult translateText(String text, String sourceHint, String targetLanguage) {
                textCalls.incrementAndGet();
                return new TranslationResult(text + "->" + targetLanguage, sourceHint);
            }

            @Override
            public TranslationResult translatePost(String postId, String postText, String targetLanguage) {
                postCalls.incrementAndGet();
                return new TranslationResult("post:" + postId + "->" + targetLanguage, "ja");
            }
        };

        TranslationResult first = TranslationCache.getOrLoadText(provider, "ja", "en", "こんにちは");
        TranslationResult second = TranslationCache.getOrLoadText(provider, "ja", "en", "こんにちは");
        assertEquals("こんにちは->en", first.text);
        assertEquals(first.text, second.text);
        assertEquals(1, textCalls.get());

        TranslationResult post1 = TranslationCache.getOrLoadPost(provider, "12345", "raw", "en");
        TranslationResult post2 = TranslationCache.getOrLoadPost(provider, "12345", "raw", "en");
        assertEquals("post:12345->en", post1.text);
        assertEquals(post1.text, post2.text);
        assertEquals(1, postCalls.get());

        AtomicInteger clearEvents = new AtomicInteger();
        TranslationCache.addClearListener(clearEvents::incrementAndGet);
        TranslationCache.clear();
        assertNull(TranslationCache.get(provider, "ja", "en", "こんにちは"));
        assertEquals(1, clearEvents.get());
    }

    @Test
    public void deduplicatesConcurrentInFlightRequestsForSameKey() throws Exception {
        AtomicInteger invocations = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            TranslationCache.Loader loader = () -> {
                invocations.incrementAndGet();
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
                return new TranslationResult("translated", "es");
            };

            Future<TranslationResult> first = pool.submit(() -> TranslationCache.getOrLoad("k1", loader));
            entered.await(5, TimeUnit.SECONDS);
            Future<TranslationResult> second = pool.submit(() -> TranslationCache.getOrLoad("k1", loader));
            Thread.sleep(50);
            release.countDown();

            assertEquals("translated", first.get(5, TimeUnit.SECONDS).text);
            assertEquals("translated", second.get(5, TimeUnit.SECONDS).text);
            assertEquals(1, invocations.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void clearDuringInFlightLoadPreventsStaleResultFromPopulatingCache() throws Exception {
        AtomicInteger invocations = new AtomicInteger();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<TranslationResult> inFlight = pool.submit(() -> TranslationCache.getOrLoad("race-key", () -> {
                invocations.incrementAndGet();
                entered.countDown();
                try {
                    release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException(interrupted);
                }
                return new TranslationResult("stale", "ja");
            }));

            assertTrue(entered.await(5, TimeUnit.SECONDS));
            TranslationCache.clear();
            release.countDown();

            assertEquals("stale", inFlight.get(5, TimeUnit.SECONDS).text);

            // Because clear() bumped the cache epoch while inFlight was running, the stale value
            // must not be retained and a subsequent getOrLoad must execute the fresh loader.
            TranslationResult fresh = TranslationCache.getOrLoad(
                    "race-key",
                    () -> {
                        invocations.incrementAndGet();
                        return new TranslationResult("fresh", "ja");
                    }
            );
            assertEquals("fresh", fresh.text);
            assertEquals(2, invocations.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void putIfEpochIgnoresStaleEpochAndAcceptsCurrentEpoch() {
        TranslationProvider stub = new TranslationProvider() {
            @Override
            public String id() {
                return "stub";
            }

            @Override
            public String displayName() {
                return "Stub";
            }

            @Override
            public boolean supportsText() {
                return true;
            }

            @Override
            public TranslationResult translateText(String text, String sourceHint, String targetLanguage) {
                return new TranslationResult(text, sourceHint);
            }

            @Override
            public TranslationResult translatePost(String postId, String postText, String targetLanguage) {
                return new TranslationResult(postText, null);
            }
        };

        long staleEpoch = TranslationCache.currentEpoch();
        TranslationCache.clear();
        TranslationCache.putIfEpoch(staleEpoch, stub, "ja", "en", "こんにちは", new TranslationResult("Stale", "ja"));
        assertNull(TranslationCache.get(stub, "ja", "en", "こんにちは"));

        long currentEpoch = TranslationCache.currentEpoch();
        TranslationCache.putIfEpoch(currentEpoch, stub, "ja", "en", "こんにちは", new TranslationResult("Hello", "ja"));
        TranslationResult stored = TranslationCache.get(stub, "ja", "en", "こんにちは");
        assertNotNull(stored);
        assertEquals("Hello", stored.text);
    }
}
